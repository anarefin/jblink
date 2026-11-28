package com.jblink.ledger.queue.consumer;

import com.jblink.ledger.queue.scheduler.DelayedQueue;
import com.jblink.ledger.service.domain.Partitions;
import com.jblink.ledger.service.model.TransactionTask;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import org.redisson.api.RStream;
import org.redisson.api.RedissonClient;
import org.redisson.api.stream.StreamMessageId;
import org.redisson.api.stream.StreamRangeArgs;
import org.redisson.client.codec.StringCodec;

/**
 * A partition's retry stream {@code ledger:q:txn:{p}:retry} (04 §4, ADR 0002). A task whose
 * retryable failure outlived the inline retries is parked in the retry delay ZSET {@link #DELAYED}
 * (ticket 18's {@link DelayedQueue}, its own key and mover) until its backoff has passed; the mover
 * then adds it here, so every entry of this stream is due. Only the partition's lease holder reads
 * it, so it has no consumer group: the holder takes the oldest entry, handles it, and deletes it
 * only afterwards, so a holder that dies mid-retry leaves the entry for the next one (a task
 * applied twice is harmless, CG-2). Backpressure (ticket 17) counts {@link #size()} plus the ZSET.
 */
public class RetryStream {

  /** The retry delay ZSET of every partition (ruling 9: a global key, no tenant). */
  public static final String DELAYED = "ledger:q:retry-delayed";

  /** The metric tag and mover-lock suffix of {@link #DELAYED}. */
  public static final String DELAYED_NAME = "retry-delayed";

  /** Field of an entry: the bounded reason of the last failure. */
  public static final String REASON = "retry_reason";

  /** One due retry. */
  public record Entry(StreamMessageId id, Map<String, String> fields) {}

  private final int partition;
  private final RStream<String, String> stream;

  public RetryStream(RedissonClient redisson, int partition) {
    this.partition = partition;
    this.stream = redisson.getStream(name(partition), StringCodec.INSTANCE);
  }

  /** {@code ledger:q:txn:{p}:retry}. */
  public static String name(int partition) {
    return Partitions.stream(partition) + ":retry";
  }

  public int partition() {
    return partition;
  }

  /**
   * Parks {@code task} (its attempt already counted) in {@code delayed} until {@code dueAt}, when
   * the mover adds it to this stream.
   */
  public void park(DelayedQueue delayed, TransactionTask task, Instant dueAt, String reason) {
    Map<String, String> fields = new LinkedHashMap<>(task.toFields());
    fields.put(REASON, reason);
    delayed.schedule(name(partition), fields, dueAt);
  }

  /** The oldest due retry, if any. */
  public Optional<Entry> next() {
    Map<StreamMessageId, Map<String, String>> oldest =
        stream.range(
            StreamRangeArgs.startId(StreamMessageId.MIN).endId(StreamMessageId.MAX).count(1));
    if (oldest == null || oldest.isEmpty()) {
      return Optional.empty();
    }
    var first = oldest.entrySet().iterator().next();
    return Optional.of(new Entry(first.getKey(), first.getValue()));
  }

  /** Deletes a handled entry. */
  public void remove(StreamMessageId id) {
    stream.remove(id);
  }

  /** Due retries waiting on this partition's stream. */
  public long size() {
    return stream.size();
  }
}
