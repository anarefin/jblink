package com.jblink.ledger.queue.consumer;

import com.jblink.ledger.service.domain.Partitions;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import org.redisson.api.RStream;
import org.redisson.api.RedissonClient;
import org.redisson.api.stream.AutoClaimResult;
import org.redisson.api.stream.PendingResult;
import org.redisson.api.stream.StreamCreateGroupArgs;
import org.redisson.api.stream.StreamMessageId;
import org.redisson.api.stream.StreamReadGroupArgs;
import org.redisson.client.RedisException;
import org.redisson.client.codec.StringCodec;

/**
 * One partition stream {@code ledger:q:txn:{p}} as seen by its consumer (ADR 0001): the single
 * consumer group, {@code XREADGROUP} of one new entry, {@code XAUTOCLAIM} of one idle pending
 * entry, and {@code XACK} followed by {@code XDEL}, so the stream length is the partition's depth
 * (not yet acknowledged entries).
 */
public class PartitionStream {

  /** {@code XAUTOCLAIM} scans at most this many cursor steps per call before giving up. */
  static final int MAX_CLAIM_STEPS = 100;

  private static final StreamMessageId CURSOR_END = new StreamMessageId(0, 0);

  private final int partition;
  private final RStream<String, String> stream;
  private final String group;
  private final String consumer;

  public PartitionStream(RedissonClient redisson, int partition, String group, String consumer) {
    this(redisson, partition, Partitions.stream(partition), group, consumer);
  }

  /** The stream {@code name} consumed as {@code partition} (the hot lane, ticket 19). */
  public PartitionStream(
      RedissonClient redisson, int partition, String name, String group, String consumer) {
    this.partition = partition;
    this.stream = redisson.getStream(name, StringCodec.INSTANCE);
    this.group = group;
    this.consumer = consumer;
  }

  public int partition() {
    return partition;
  }

  /** Creates the consumer group (and the stream) unless it exists; it reads from the start. */
  public void ensureGroup() {
    try {
      stream.createGroup(StreamCreateGroupArgs.name(group).id(StreamMessageId.ALL).makeStream());
    } catch (RedisException e) {
      if (e.getMessage() == null || !e.getMessage().contains("BUSYGROUP")) {
        throw e;
      }
    }
  }

  /** The next entry never delivered to the group, waiting up to {@code block} for one. */
  public Optional<PartitionMessage> readNew(Duration block) {
    Map<StreamMessageId, Map<String, String>> read =
        stream.readGroup(
            group, consumer, StreamReadGroupArgs.neverDelivered().count(1).timeout(block));
    if (read == null || read.isEmpty()) {
      return Optional.empty();
    }
    var first = read.entrySet().iterator().next();
    return Optional.of(new PartitionMessage(partition, first.getKey(), first.getValue(), false));
  }

  /** Takes over the oldest pending entry idle for at least {@code minIdle}, from any consumer. */
  public Optional<PartitionMessage> claimIdle(Duration minIdle) {
    StreamMessageId cursor = StreamMessageId.MIN;
    for (int step = 0; step < MAX_CLAIM_STEPS; step++) {
      AutoClaimResult<String, String> result =
          stream.autoClaim(group, consumer, minIdle.toMillis(), TimeUnit.MILLISECONDS, cursor, 1);
      Map<StreamMessageId, Map<String, String>> messages = result.getMessages();
      if (messages != null && !messages.isEmpty()) {
        var first = messages.entrySet().iterator().next();
        return Optional.of(new PartitionMessage(partition, first.getKey(), first.getValue(), true));
      }
      cursor = result.getNextId();
      if (cursor == null || CURSOR_END.equals(cursor)) {
        return Optional.empty();
      }
    }
    return Optional.empty();
  }

  /**
   * Whether another consumer (a previous lease holder) still has pending entries. Until they are
   * claimed, reading new entries would overtake them.
   */
  public boolean othersPending() {
    PendingResult pending = stream.getPendingInfo(group);
    if (pending == null || pending.getTotal() == 0) {
      return false;
    }
    return pending.getConsumerNames().entrySet().stream()
        .anyMatch(e -> !e.getKey().equals(consumer) && e.getValue() > 0);
  }

  /** Acknowledges {@code id} and deletes the entry. */
  public void acknowledge(StreamMessageId id) {
    stream.ack(group, id);
    stream.remove(id);
  }

  /** Entries not yet acknowledged (new plus pending). */
  public long depth() {
    return stream.size();
  }
}
