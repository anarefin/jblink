package com.jblink.ledger.queue.consumer;

import com.jblink.ledger.queue.producer.RedisInflightActionQueue;
import com.jblink.ledger.service.InflightService;
import com.jblink.ledger.service.domain.InflightKeys;
import com.jblink.ledger.service.metrics.LedgerMetrics;
import com.jblink.ledger.service.model.InflightActionTask;
import com.jblink.ledger.service.model.TaskOutcome;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.redisson.api.RStream;
import org.redisson.api.RedissonClient;
import org.redisson.api.stream.AutoClaimResult;
import org.redisson.api.stream.StreamCreateGroupArgs;
import org.redisson.api.stream.StreamMessageId;
import org.redisson.api.stream.StreamReadGroupArgs;
import org.redisson.client.RedisException;
import org.redisson.client.codec.StringCodec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;

/**
 * The consumers of {@code ledger:q:inflight-commit} (03 §7 IF-7, 04 §3.1; {@code
 * ledger.queue.inflight-workers}, default 4), on virtual threads in the worker consumer group.
 * Order across holds does not matter here: actions on one hold are serialized by its {@code
 * inflight-action} lock and settle each leg under a deterministic reference, so any consumer may
 * take any entry. Each entry is run through {@link InflightService#runQueued}; a final outcome is
 * acknowledged (and the hold's pending marker cleared), a transient failure is left pending and
 * claimed again with {@code XAUTOCLAIM} once idle past the visibility timeout. A malformed entry is
 * acknowledged and dropped with a warning.
 */
public class InflightActionWorker implements SmartLifecycle {

  public static final String PROCESSING_METRIC = "ledger.queue.inflight.processing.duration";

  private static final Logger log = LoggerFactory.getLogger(InflightActionWorker.class);

  private final RStream<String, String> stream;
  private final InflightService inflight;
  private final RedisInflightActionQueue queue;
  private final String group;
  private final String instanceId;
  private final int workers;
  private final Duration visibilityTimeout;
  private final Duration pollTimeout;
  private final Duration shutdownTimeout;
  private final MeterRegistry meters;
  private final List<Thread> threads = new ArrayList<>();
  private volatile boolean running;

  public InflightActionWorker(
      RedissonClient redisson,
      InflightService inflight,
      RedisInflightActionQueue queue,
      String group,
      String instanceId,
      int workers,
      Duration visibilityTimeout,
      Duration pollTimeout,
      Duration shutdownTimeout,
      MeterRegistry meters) {
    this.stream = redisson.getStream(InflightKeys.STREAM, StringCodec.INSTANCE);
    this.inflight = inflight;
    this.queue = queue;
    this.group = group;
    this.instanceId = instanceId;
    this.workers = workers;
    this.visibilityTimeout = visibilityTimeout;
    this.pollTimeout = pollTimeout;
    this.shutdownTimeout = shutdownTimeout;
    this.meters = meters;
  }

  @Override
  public synchronized void start() {
    if (running) {
      return;
    }
    running = true;
    for (int i = 0; i < workers; i++) {
      String consumer = instanceId + "-inflight-" + i;
      threads.add(Thread.ofVirtual().name("inflight-consumer-" + i).start(() -> loop(consumer)));
    }
    log.info("inflight action worker started with {} consumers", workers);
  }

  @Override
  public void stop() {
    List<Thread> stopping;
    synchronized (this) {
      running = false;
      stopping = new ArrayList<>(threads);
      threads.clear();
    }
    long deadline = System.nanoTime() + shutdownTimeout.toNanos();
    for (Thread t : stopping) {
      long wait = deadline - System.nanoTime();
      if (wait > 0) {
        try {
          t.join(Duration.ofNanos(wait));
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
          return;
        }
      }
    }
  }

  @Override
  public boolean isRunning() {
    return running;
  }

  private void loop(String consumer) {
    long nextClaim = 0;
    while (running) {
      try {
        ensureGroup();
        Map.Entry<StreamMessageId, Map<String, String>> entry = null;
        if (System.nanoTime() - nextClaim >= 0) {
          entry = claimIdle(consumer);
          nextClaim = System.nanoTime() + TimeUnit.SECONDS.toNanos(1);
        }
        if (entry == null && running) {
          entry = readNew(consumer);
        }
        if (entry != null) {
          handle(entry.getKey(), entry.getValue());
        }
      } catch (RuntimeException e) {
        log.warn("inflight consumer {} failed: {}", consumer, e.toString());
        if (String.valueOf(e.getMessage()).contains("NOGROUP")) {
          groupReady = false; // Redis lost the stream (flush, restart): create the group again
        }
        sleep();
      }
    }
  }

  void handle(StreamMessageId id, Map<String, String> fields) {
    long started = System.nanoTime();
    String result;
    InflightActionTask task;
    try {
      task = InflightActionTask.fromFields(fields);
    } catch (IllegalArgumentException e) {
      log.warn("dropping malformed inflight action {}: {}", id, e.getMessage());
      acknowledge(id);
      record(started, "malformed");
      return;
    }
    TaskOutcome outcome = inflight.runQueued(task);
    if (outcome.acknowledge()) {
      acknowledge(id);
      queue.completed(task);
      result = outcome.kind().name().toLowerCase(Locale.ROOT);
    } else {
      RuntimeException failure = outcome.failure();
      log.warn(
          "inflight action on {} left for redelivery: {}",
          task.transactionId(),
          failure == null ? "unknown" : failure.toString());
      result = "failed";
    }
    record(started, result);
  }

  private void record(long started, String result) {
    LedgerMetrics.timer(meters, PROCESSING_METRIC, "result", result)
        .record(System.nanoTime() - started, TimeUnit.NANOSECONDS);
  }

  private volatile boolean groupReady;

  private void ensureGroup() {
    if (groupReady) {
      return;
    }
    try {
      stream.createGroup(StreamCreateGroupArgs.name(group).id(StreamMessageId.ALL).makeStream());
    } catch (RedisException e) {
      if (e.getMessage() == null || !e.getMessage().contains("BUSYGROUP")) {
        throw e;
      }
    }
    groupReady = true;
  }

  private Map.@org.jspecify.annotations.Nullable Entry<StreamMessageId, Map<String, String>>
      claimIdle(String consumer) {
    AutoClaimResult<String, String> result =
        stream.autoClaim(
            group,
            consumer,
            visibilityTimeout.toMillis(),
            TimeUnit.MILLISECONDS,
            StreamMessageId.MIN,
            1);
    Map<StreamMessageId, Map<String, String>> messages = result.getMessages();
    if (messages == null || messages.isEmpty()) {
      return null;
    }
    return messages.entrySet().iterator().next();
  }

  private Map.@org.jspecify.annotations.Nullable Entry<StreamMessageId, Map<String, String>>
      readNew(String consumer) {
    Map<StreamMessageId, Map<String, String>> read =
        stream.readGroup(
            group, consumer, StreamReadGroupArgs.neverDelivered().count(1).timeout(pollTimeout));
    if (read == null || read.isEmpty()) {
      return null;
    }
    return read.entrySet().iterator().next();
  }

  private void acknowledge(StreamMessageId id) {
    stream.ack(group, id);
    stream.remove(id);
  }

  private static void sleep() {
    try {
      Thread.sleep(500);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }
}
