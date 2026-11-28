package com.jblink.ledger.integration.search;

import com.jblink.ledger.common.util.RedisKeys;
import com.jblink.ledger.service.metrics.LedgerMetrics;
import com.jblink.ledger.service.model.IndexTask;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.jspecify.annotations.Nullable;
import org.redisson.api.RStream;
import org.redisson.api.RedissonClient;
import org.redisson.api.stream.AutoClaimResult;
import org.redisson.api.stream.StreamAddArgs;
import org.redisson.api.stream.StreamCreateGroupArgs;
import org.redisson.api.stream.StreamMessageId;
import org.redisson.api.stream.StreamReadGroupArgs;
import org.redisson.client.RedisException;
import org.redisson.client.codec.StringCodec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;

/**
 * The consumers of {@code ledger:q:index} (08 §4), on virtual threads in one consumer group. Each
 * reads up to {@code index-batch-size} tasks and hands them to the {@link SearchIndexer} together,
 * so a batch is one import per collection.
 *
 * <ul>
 *   <li>Backpressure (Typesense 503 or {@code OUT_OF_MEMORY}, or Typesense unreachable): the batch
 *       is retried every {@code backpressure-retry-interval} without counting an attempt; each
 *       retry after a 503/out-of-memory answer counts {@value #BACKPRESSURE_METRIC}. If the worker
 *       stops meanwhile the entries stay pending and are claimed again later.
 *   <li>A failed task is added again with its attempt raised, and dropped (with an error log and
 *       {@value #FAILED_METRIC}) once it reaches {@code index-max-attempts}.
 *   <li>Every entry is acknowledged once handled; one idle past the visibility timeout (a crashed
 *       consumer) is claimed again with {@code XAUTOCLAIM}.
 * </ul>
 */
public class IndexWorker implements SmartLifecycle {

  public static final String BACKPRESSURE_METRIC = "ledger.search.backpressure.retry.total";
  public static final String FAILED_METRIC = "ledger.search.index.failed.total";
  public static final String INDEXED_METRIC = "ledger.search.index.tasks.total";
  static final String GROUP = "ledger-indexers";

  private static final Logger log = LoggerFactory.getLogger(IndexWorker.class);

  private final RedissonClient redisson;
  private final RStream<String, String> stream;
  private final SearchIndexer indexer;
  private final SearchProperties properties;
  private final String instanceId;
  private final Duration pollTimeout;
  private final MeterRegistry meters;
  private final List<Thread> threads = new ArrayList<>();
  private volatile boolean running;
  private volatile boolean groupReady;

  public IndexWorker(
      RedissonClient redisson,
      SearchIndexer indexer,
      SearchProperties properties,
      String instanceId,
      Duration pollTimeout,
      MeterRegistry meters) {
    this.redisson = redisson;
    this.stream = redisson.getStream(IndexDispatcher.STREAM, StringCodec.INSTANCE);
    this.indexer = indexer;
    this.properties = properties;
    this.instanceId = instanceId;
    this.pollTimeout = pollTimeout;
    this.meters = meters;
  }

  @Override
  public synchronized void start() {
    if (running) {
      return;
    }
    running = true;
    for (int i = 0; i < properties.indexConsumers(); i++) {
      String consumer = instanceId + "-index-" + i;
      threads.add(Thread.ofVirtual().name("index-consumer-" + i).start(() -> loop(consumer)));
    }
    log.info("search indexer started with {} consumers", properties.indexConsumers());
  }

  @Override
  public void stop() {
    List<Thread> stopping;
    synchronized (this) {
      running = false;
      stopping = new ArrayList<>(threads);
      threads.clear();
    }
    for (Thread t : stopping) {
      t.interrupt();
      try {
        t.join(Duration.ofSeconds(10));
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        return;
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
        Map<StreamMessageId, Map<String, String>> entries = Map.of();
        if (System.nanoTime() - nextClaim >= 0) {
          entries = claimIdle(consumer);
          nextClaim = System.nanoTime() + TimeUnit.SECONDS.toNanos(1);
        }
        if (entries.isEmpty() && running) {
          entries = readNew(consumer);
        }
        if (!entries.isEmpty()) {
          handle(entries);
        }
      } catch (RuntimeException e) {
        if (!running) {
          return;
        }
        log.warn("index consumer {} failed: {}", consumer, e.toString());
        if (String.valueOf(e.getMessage()).contains("NOGROUP")) {
          groupReady = false;
        }
        pause(Duration.ofMillis(500));
      }
    }
  }

  /** Indexes one batch of stream entries and acknowledges them (see the class comment). */
  void handle(Map<StreamMessageId, Map<String, String>> entries) {
    List<StreamMessageId> ids = new ArrayList<>();
    List<IndexTask> tasks = new ArrayList<>();
    for (Map.Entry<StreamMessageId, Map<String, String>> e : entries.entrySet()) {
      try {
        tasks.add(IndexTask.fromFields(e.getValue()));
        ids.add(e.getKey());
      } catch (IllegalArgumentException malformed) {
        log.warn("dropping malformed index task {}: {}", e.getKey(), malformed.getMessage());
        acknowledge(e.getKey());
      }
    }
    if (tasks.isEmpty()) {
      return;
    }
    // Cleared before the re-read: a metadata update committed after it queues its own refresh.
    for (IndexTask t : tasks) {
      if (t.mode() == IndexTask.Mode.REFRESH) {
        redisson
            .getBucket(
                RedisKeys.searchIndexRefresh(t.tenantId(), t.collection(), t.documentId()),
                StringCodec.INSTANCE)
            .delete();
      }
    }
    SearchIndexer.Result result = indexer.index(tasks);
    while (result.backpressure()) {
      TypesenseException cause = result.cause();
      if (cause != null && cause.isBackpressure()) {
        LedgerMetrics.counter(meters, BACKPRESSURE_METRIC).increment();
      }
      log.warn(
          "typesense backpressure on {} index tasks; retrying in {}: {}",
          tasks.size(),
          properties.backpressureRetryInterval(),
          cause == null ? "unknown" : cause.getMessage());
      if (!pause(properties.backpressureRetryInterval()) || !running) {
        return; // left pending; claimed again later
      }
      result = indexer.index(tasks);
    }
    for (int i = 0; i < tasks.size(); i++) {
      String failure = result.failed().get(i);
      if (failure != null) {
        retryOrDrop(tasks.get(i), failure);
      } else {
        LedgerMetrics.counter(meters, INDEXED_METRIC, "collection", tasks.get(i).collection())
            .increment();
      }
      acknowledge(ids.get(i));
    }
  }

  private void retryOrDrop(IndexTask task, String failure) {
    IndexTask next = task.nextAttempt();
    if (next.attempt() >= properties.indexMaxAttempts()) {
      LedgerMetrics.counter(meters, FAILED_METRIC, "collection", task.collection()).increment();
      log.error(
          "index task {} {} of tenant {} failed after {} attempts and is dropped: {}",
          task.collection(),
          task.documentId(),
          task.tenantId(),
          next.attempt(),
          failure);
      return;
    }
    log.warn(
        "index task {} {} attempt {} failed: {}",
        task.collection(),
        task.documentId(),
        next.attempt(),
        failure);
    stream.add(StreamAddArgs.entries(next.toFields()));
  }

  private void ensureGroup() {
    if (groupReady) {
      return;
    }
    try {
      stream.createGroup(StreamCreateGroupArgs.name(GROUP).id(StreamMessageId.ALL).makeStream());
    } catch (RedisException e) {
      if (e.getMessage() == null || !e.getMessage().contains("BUSYGROUP")) {
        throw e;
      }
    }
    groupReady = true;
  }

  private Map<StreamMessageId, Map<String, String>> claimIdle(String consumer) {
    AutoClaimResult<String, String> result =
        stream.autoClaim(
            GROUP,
            consumer,
            properties.visibilityTimeout().toMillis(),
            TimeUnit.MILLISECONDS,
            StreamMessageId.MIN,
            properties.indexBatchSize());
    Map<StreamMessageId, Map<String, String>> messages = result.getMessages();
    return messages == null ? Map.of() : messages;
  }

  private Map<StreamMessageId, Map<String, String>> readNew(String consumer) {
    @Nullable Map<StreamMessageId, Map<String, String>> read =
        stream.readGroup(
            GROUP,
            consumer,
            StreamReadGroupArgs.neverDelivered()
                .count(properties.indexBatchSize())
                .timeout(pollTimeout));
    return read == null ? Map.of() : read;
  }

  private void acknowledge(StreamMessageId id) {
    stream.ack(GROUP, id);
    stream.remove(id);
  }

  /** Sleeps; false when interrupted. */
  private static boolean pause(Duration d) {
    try {
      Thread.sleep(d);
      return true;
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return false;
    }
  }
}
