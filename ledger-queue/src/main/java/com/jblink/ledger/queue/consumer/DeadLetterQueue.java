package com.jblink.ledger.queue.consumer;

import com.jblink.ledger.service.metrics.LedgerMetrics;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.Map;
import org.redisson.api.BatchOptions;
import org.redisson.api.RBatch;
import org.redisson.api.RedissonClient;
import org.redisson.api.stream.StreamAddArgs;
import org.redisson.client.codec.StringCodec;

/**
 * The dead-letter stream {@code ledger:q:dlq} (04 §3.1, ADR 0001): messages no worker can ever
 * process (an unreadable entry, a task with no queued parent, a rejection that kept failing past
 * the max attempts). Each keeps its original fields plus where it came from and why, and is counted
 * per partition ({@code ledger:q:dlq:count:{p}}, added atomically with the entry, and the {@code
 * ledger.queue.dlq.total{partition}} counter). Nothing reads it automatically: operators inspect
 * and re-drive it.
 */
public class DeadLetterQueue {

  public static final String STREAM = "ledger:q:dlq";
  public static final String COUNT_PREFIX = "ledger:q:dlq:count:";
  public static final String METRIC = "ledger.queue.dlq.total";

  public static final String PARTITION = "dlq_partition";
  public static final String SOURCE = "dlq_source";
  public static final String ERROR = "dlq_error";
  public static final String AT = "dlq_at";

  /** Longest error text kept on an entry. */
  static final int MAX_ERROR = 500;

  private final RedissonClient redisson;
  private final MeterRegistry meters;
  private final Clock clock;

  public DeadLetterQueue(RedissonClient redisson, MeterRegistry meters, Clock clock) {
    this.redisson = redisson;
    this.meters = meters;
    this.clock = clock;
  }

  /**
   * Adds the message read from {@code source} on {@code partition}; throws if Redis fails, so the
   * caller leaves the message where it is rather than lose it.
   */
  public void add(int partition, String source, Map<String, String> fields, String error) {
    Map<String, String> entry = new LinkedHashMap<>(fields);
    entry.put(PARTITION, Integer.toString(partition));
    entry.put(SOURCE, source);
    entry.put(ERROR, error.length() > MAX_ERROR ? error.substring(0, MAX_ERROR) : error);
    entry.put(AT, clock.instant().toString());
    RBatch batch =
        redisson.createBatch(
            BatchOptions.defaults().executionMode(BatchOptions.ExecutionMode.IN_MEMORY_ATOMIC));
    @SuppressWarnings("FutureReturnValueIgnored")
    var _ =
        batch
            .<String, String>getStream(STREAM, StringCodec.INSTANCE)
            .addAsync(StreamAddArgs.entries(entry));
    @SuppressWarnings("FutureReturnValueIgnored")
    var _ = batch.getAtomicLong(COUNT_PREFIX + partition).incrementAndGetAsync();
    batch.execute();
    LedgerMetrics.counter(meters, METRIC, "partition", Integer.toString(partition)).increment();
  }

  /** Messages dead-lettered from {@code partition} so far. */
  public static long count(RedissonClient redisson, int partition) {
    return redisson.getAtomicLong(COUNT_PREFIX + partition).get();
  }

  /** Entries in the dead-letter stream. */
  public static long size(RedissonClient redisson) {
    return redisson.getStream(STREAM, StringCodec.INSTANCE).size();
  }
}
