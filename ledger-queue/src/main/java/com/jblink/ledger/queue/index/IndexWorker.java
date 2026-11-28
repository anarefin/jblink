package com.jblink.ledger.queue.index;

import com.jblink.ledger.common.util.RedisKeys;
import com.jblink.ledger.queue.support.StreamConsumerPool;
import com.jblink.ledger.service.SearchIndexing;
import com.jblink.ledger.service.metrics.LedgerMetrics;
import com.jblink.ledger.service.model.IndexTask;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.redisson.api.RedissonClient;
import org.redisson.api.stream.StreamAddArgs;
import org.redisson.api.stream.StreamMessageId;
import org.redisson.client.codec.StringCodec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The consumers of {@code ledger:q:index} (08 §4), on virtual threads in one consumer group ({@link
 * StreamConsumerPool}). Each reads up to {@code index-batch-size} tasks and hands them to the
 * {@link SearchIndexing} port together, so a batch is one import per collection.
 *
 * <ul>
 *   <li>Backpressure (the engine's 503 or {@code OUT_OF_MEMORY}, or the engine unreachable): the
 *       batch is retried every {@code backpressure-retry-interval} without counting an attempt;
 *       each retry after a 503/out-of-memory answer counts {@value #BACKPRESSURE_METRIC}. If the
 *       worker stops meanwhile the entries stay pending and are claimed again later.
 *   <li>A failed task is added again with its attempt raised, and dropped (with an error log and
 *       {@value #FAILED_METRIC}) once it reaches {@code index-max-attempts}.
 *   <li>Every entry is acknowledged once handled; one idle past the visibility timeout (a crashed
 *       consumer) is claimed again with {@code XAUTOCLAIM}.
 * </ul>
 */
public class IndexWorker extends StreamConsumerPool {

  public static final String BACKPRESSURE_METRIC = "ledger.search.backpressure.retry.total";
  public static final String FAILED_METRIC = "ledger.search.index.failed.total";
  public static final String INDEXED_METRIC = "ledger.search.index.tasks.total";
  static final String GROUP = "ledger-indexers";

  private static final Logger log = LoggerFactory.getLogger(IndexWorker.class);

  /**
   * The pool's settings.
   *
   * @param consumers {@code ledger.search.index-consumers}
   * @param batchSize {@code ledger.search.index-batch-size}
   * @param maxAttempts {@code ledger.search.index-max-attempts}
   */
  public record Options(
      int consumers,
      int batchSize,
      int maxAttempts,
      Duration visibilityTimeout,
      Duration backpressureRetryInterval,
      Duration pollTimeout) {}

  private final RedissonClient redisson;
  private final SearchIndexing indexer;
  private final Options options;
  private final MeterRegistry meters;

  public IndexWorker(
      RedissonClient redisson,
      SearchIndexing indexer,
      Options options,
      String instanceId,
      MeterRegistry meters) {
    super(
        redisson,
        RedisKeys.Global.indexStream(),
        new Settings(
            "index",
            GROUP,
            instanceId,
            options.consumers(),
            options.batchSize(),
            options.visibilityTimeout(),
            options.pollTimeout(),
            Duration.ofSeconds(10),
            true));
    this.redisson = redisson;
    this.indexer = indexer;
    this.options = options;
    this.meters = meters;
  }

  /** Indexes one batch of stream entries and acknowledges them (see the class comment). */
  @Override
  protected void handle(Map<StreamMessageId, Map<String, String>> entries) {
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
    SearchIndexing.Result result = indexer.index(tasks);
    while (result.backpressure()) {
      if (result.overloaded()) {
        LedgerMetrics.counter(meters, BACKPRESSURE_METRIC).increment();
      }
      log.warn(
          "search backpressure on {} index tasks; retrying in {}: {}",
          tasks.size(),
          options.backpressureRetryInterval(),
          result.reason() == null ? "unknown" : result.reason());
      if (!pause(options.backpressureRetryInterval()) || !isRunning()) {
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
    if (next.attempt() >= options.maxAttempts()) {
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
    stream().add(StreamAddArgs.entries(next.toFields()));
  }
}
