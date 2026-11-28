package com.jblink.ledger.queue.producer;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.ServiceUnavailableException;
import com.jblink.ledger.queue.config.BackpressureProperties;
import com.jblink.ledger.queue.consumer.RetryStream;
import com.jblink.ledger.queue.scheduler.DelayedQueue;
import com.jblink.ledger.service.QueueBackpressure;
import com.jblink.ledger.service.domain.Partitions;
import com.jblink.ledger.service.metrics.LedgerMetrics;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.LongSupplier;
import org.redisson.api.RBatch;
import org.redisson.api.RFuture;
import org.redisson.api.RedissonClient;
import org.redisson.api.redisnode.RedisNode;
import org.redisson.api.redisnode.RedisNodes;
import org.redisson.client.codec.StringCodec;
import org.redisson.config.Config;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Backpressure on the queued path (04 §7), a port of Jblink {@code queue_backpressure.go}. Checked
 * before each queued transaction is persisted, it refuses with 503 {@code QUEUE_BACKPRESSURE} when
 *
 * <ul>
 *   <li>Redis {@code used_memory / maxmemory} reaches {@code memory-percent} (85), or
 *   <li>{@code max-pending-tasks > 0} and the entries waiting across the transaction queues reach
 *       it: every partition stream (new and delivered, unacknowledged), its retry stream, the hot
 *       lane, the scheduled ZSET and the retry delay ZSET.
 * </ul>
 *
 * The verdict is reused for {@code check-interval} (500 ms). If the check itself fails the request
 * proceeds (fail-open), and {@value #CHECK_ERRORS_METRIC} counts it. Refusals are counted in
 * {@value #REJECTED_METRIC}{@code {queue, reason}}.
 */
public class RedisQueueBackpressure implements QueueBackpressure {

  public static final String REJECTED_METRIC = QueueBackpressure.REJECTED_METRIC;
  public static final String CHECK_ERRORS_METRIC = "ledger.queue.backpressure.check.errors.total";

  /** The hot-pair lane (04 §3.6, ticket 19); counted when it exists. */
  static final String HOT_LANE = "ledger:q:txn:hot";

  private static final Logger log = LoggerFactory.getLogger(RedisQueueBackpressure.class);

  /** Reads Redis memory use. */
  @FunctionalInterface
  public interface MemoryProbe {
    RedisMemoryInfo read();
  }

  /** Counts the entries waiting across the transaction queues. */
  @FunctionalInterface
  public interface PendingCounter {
    long count();
  }

  private enum Verdict {
    ALLOW,
    MEMORY,
    PENDING
  }

  private final BackpressureProperties properties;
  private final MemoryProbe memory;
  private final PendingCounter pending;
  private final MeterRegistry meters;
  private final LongSupplier nanoTime;
  private final ReentrantLock lock = new ReentrantLock();
  private Verdict cached = Verdict.ALLOW;
  private long checkedAt;
  private boolean checked;

  public RedisQueueBackpressure(
      BackpressureProperties properties,
      MemoryProbe memory,
      PendingCounter pending,
      MeterRegistry meters,
      LongSupplier nanoTime) {
    this.properties = properties;
    this.memory = memory;
    this.pending = pending;
    this.meters = meters;
    this.nanoTime = nanoTime;
  }

  /** Backpressure reading the given Redis for {@code numberOfQueues} partitions. */
  public static RedisQueueBackpressure of(
      RedissonClient redisson,
      int numberOfQueues,
      BackpressureProperties properties,
      MeterRegistry meters) {
    return new RedisQueueBackpressure(
        properties,
        () -> memory(redisson),
        () -> pending(redisson, numberOfQueues),
        meters,
        System::nanoTime);
  }

  @Override
  public void assertEnqueueAllowed() {
    if (!properties.enabled()) {
      return;
    }
    Verdict verdict;
    try {
      verdict = verdict();
    } catch (RuntimeException e) {
      LedgerMetrics.counter(meters, CHECK_ERRORS_METRIC).increment();
      log.warn("queue backpressure check failed; allowing enqueue: {}", e.toString());
      return;
    }
    if (verdict == Verdict.ALLOW) {
      return;
    }
    LedgerMetrics.counter(
            meters,
            REJECTED_METRIC,
            "queue",
            QueueBackpressure.QUEUE_TAG,
            "reason",
            verdict == Verdict.MEMORY ? "memory" : "pending_tasks")
        .increment();
    throw new ServiceUnavailableException(ErrorCode.QUEUE_BACKPRESSURE, QueueBackpressure.MESSAGE);
  }

  /** Jblink {@code evaluateBackpressure}, uncached: whether a new task would be refused. */
  public boolean evaluate() {
    return evaluateVerdict() != Verdict.ALLOW;
  }

  private Verdict verdict() {
    lock.lock();
    try {
      long now = nanoTime.getAsLong();
      if (checked && now - checkedAt < properties.checkInterval().toNanos()) {
        return cached;
      }
      cached = evaluateVerdict();
      checkedAt = now;
      checked = true;
      return cached;
    } finally {
      lock.unlock();
    }
  }

  private Verdict evaluateVerdict() {
    if (memory.read().reaches(properties.memoryPercent())) {
      return Verdict.MEMORY;
    }
    long max = properties.maxPendingTasks();
    if (max > 0 && pending.count() >= max) {
      return Verdict.PENDING;
    }
    return Verdict.ALLOW;
  }

  /** {@code INFO memory} of the master(s) holding the queues; the fullest in a cluster. */
  static RedisMemoryInfo memory(RedissonClient redisson) {
    Config config = redisson.getConfig();
    if (config.isClusterConfig()) {
      RedisMemoryInfo fullest = new RedisMemoryInfo(0, 0);
      for (RedisNode master : redisson.getRedisNodes(RedisNodes.CLUSTER).getMasters()) {
        RedisMemoryInfo info = info(master);
        if (info.fullerThan(fullest)) {
          fullest = info;
        }
      }
      return fullest;
    }
    if (config.isSentinelConfig()) {
      return info(redisson.getRedisNodes(RedisNodes.SENTINEL_MASTER_SLAVE).getMaster());
    }
    if (config.isSingleConfig()) {
      return info(redisson.getRedisNodes(RedisNodes.SINGLE).getInstance());
    }
    return info(redisson.getRedisNodes(RedisNodes.MASTER_SLAVE).getMaster());
  }

  private static RedisMemoryInfo info(RedisNode node) {
    return RedisMemoryInfo.of(node.info(RedisNode.InfoSection.MEMORY));
  }

  /** Pending + delayed + retry entries across the transaction queues, in one round trip. */
  static long pending(RedissonClient redisson, int numberOfQueues) {
    RBatch batch = redisson.createBatch();
    List<RFuture<? extends Number>> sizes = new ArrayList<>();
    for (int p = 1; p <= numberOfQueues; p++) {
      sizes.add(batch.getStream(Partitions.stream(p), StringCodec.INSTANCE).sizeAsync());
      sizes.add(batch.getStream(RetryStream.name(p), StringCodec.INSTANCE).sizeAsync());
    }
    sizes.add(batch.getStream(HOT_LANE, StringCodec.INSTANCE).sizeAsync());
    sizes.add(batch.getScoredSortedSet(DelayedQueue.KEY, StringCodec.INSTANCE).sizeAsync());
    sizes.add(batch.getScoredSortedSet(RetryStream.DELAYED, StringCodec.INSTANCE).sizeAsync());
    batch.execute();
    long total = 0;
    for (RFuture<? extends Number> size : sizes) {
      total += size.toCompletableFuture().join().longValue();
    }
    return total;
  }
}
