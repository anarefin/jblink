package com.jblink.ledger.queue.consumer;

import com.jblink.ledger.service.InflightService;
import com.jblink.ledger.service.metrics.LedgerMetrics;
import com.jblink.ledger.service.model.InflightTimer;
import com.jblink.ledger.service.model.TaskOutcome;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.jspecify.annotations.Nullable;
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
 * The consumers of {@code ledger:q:inflight-expiry} (03 §7 IF-11, 04 §5; ticket 21): due inflight
 * timers, added by the {@code inflight-delayed} mover. Like {@link InflightActionWorker}, any
 * consumer may take any entry, since actions on one hold are serialized by its {@code
 * inflight-action} lock. Each entry runs through {@link InflightService#runTimer} under its tenant;
 * a final outcome (applied, or nothing left to do) is acknowledged, a retryable one (lock
 * contention, a manual queued action pending) is left pending and claimed again with {@code
 * XAUTOCLAIM} once idle past the visibility timeout. A malformed entry is dropped with a warning.
 */
public class InflightTimerWorker implements SmartLifecycle {

  public static final String PROCESSING_METRIC = "ledger.queue.inflight-timer.processing.duration";

  private static final Logger log = LoggerFactory.getLogger(InflightTimerWorker.class);

  private final RStream<String, String> stream;
  private final InflightService inflight;
  private final String group;
  private final String instanceId;
  private final int workers;
  private final Duration visibilityTimeout;
  private final Duration pollTimeout;
  private final Duration shutdownTimeout;
  private final MeterRegistry meters;
  private final List<Thread> threads = new ArrayList<>();
  private volatile boolean running;
  private volatile boolean groupReady;

  public InflightTimerWorker(
      RedissonClient redisson,
      String streamName,
      InflightService inflight,
      String group,
      String instanceId,
      int workers,
      Duration visibilityTimeout,
      Duration pollTimeout,
      Duration shutdownTimeout,
      MeterRegistry meters) {
    this.stream = redisson.getStream(streamName, StringCodec.INSTANCE);
    this.inflight = inflight;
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
      String consumer = instanceId + "-inflight-timer-" + i;
      threads.add(
          Thread.ofVirtual().name("inflight-timer-consumer-" + i).start(() -> loop(consumer)));
    }
    log.info("inflight timer worker started with {} consumers", workers);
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
        log.warn("inflight timer consumer {} failed: {}", consumer, e.toString());
        if (String.valueOf(e.getMessage()).contains("NOGROUP")) {
          groupReady = false; // Redis lost the stream (flush, restart): create the group again
        }
        sleep();
      }
    }
  }

  void handle(StreamMessageId id, Map<String, String> fields) {
    long started = System.nanoTime();
    InflightTimer timer;
    try {
      timer = InflightTimer.fromFields(fields);
    } catch (IllegalArgumentException e) {
      log.warn("dropping malformed inflight timer {}: {}", id, e.getMessage());
      acknowledge(id);
      record(started, "malformed");
      return;
    }
    TaskOutcome outcome = inflight.runTimer(timer);
    String result;
    if (outcome.acknowledge()) {
      acknowledge(id);
      result = outcome.kind().name().toLowerCase(Locale.ROOT);
    } else {
      RuntimeException failure = outcome.failure();
      log.info(
          "inflight timer {} left for redelivery: {}",
          timer.taskId(),
          failure == null ? "unknown" : failure.toString());
      result = "failed";
    }
    record(started, result);
  }

  private void record(long started, String result) {
    LedgerMetrics.timer(meters, PROCESSING_METRIC, "result", result)
        .record(System.nanoTime() - started, TimeUnit.NANOSECONDS);
  }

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

  private Map.@Nullable Entry<StreamMessageId, Map<String, String>> claimIdle(String consumer) {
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

  private Map.@Nullable Entry<StreamMessageId, Map<String, String>> readNew(String consumer) {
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
