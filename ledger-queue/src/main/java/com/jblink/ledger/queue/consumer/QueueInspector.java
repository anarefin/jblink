package com.jblink.ledger.queue.consumer;

import com.jblink.ledger.queue.lease.PartitionLeases;
import com.jblink.ledger.service.domain.Partitions;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.redisson.api.RStream;
import org.redisson.api.RedissonClient;
import org.redisson.client.RedisException;
import org.redisson.client.codec.StringCodec;

/**
 * The operator view of the partition queues (09 §2, {@code /actuator/queues}): per partition, the
 * entries not yet acknowledged, how many of them are delivered and pending, and which instance
 * holds the lease. Read live from Redis, so it works on any instance.
 */
public class QueueInspector {

  /**
   * One partition.
   *
   * @param depth entries not yet acknowledged (acknowledged entries are deleted)
   * @param pending of those, delivered to a consumer and not yet acknowledged
   * @param leaseOwner the instance id holding the lease, if any
   */
  public record PartitionStatus(
      int partition, String stream, long depth, long pending, @Nullable String leaseOwner) {}

  private final RedissonClient redisson;
  private final int numberOfQueues;
  private final String consumerGroup;

  public QueueInspector(RedissonClient redisson, int numberOfQueues, String consumerGroup) {
    this.redisson = redisson;
    this.numberOfQueues = numberOfQueues;
    this.consumerGroup = consumerGroup;
  }

  public int numberOfQueues() {
    return numberOfQueues;
  }

  /** Every partition, in order. */
  public List<PartitionStatus> partitions() {
    List<PartitionStatus> result = new ArrayList<>();
    for (int p = 1; p <= numberOfQueues; p++) {
      String name = Partitions.stream(p);
      RStream<String, String> stream = redisson.getStream(name, StringCodec.INSTANCE);
      result.add(
          new PartitionStatus(
              p,
              name,
              stream.size(),
              pending(stream),
              PartitionLeases.holder(redisson, p).orElse(null)));
    }
    return result;
  }

  private long pending(RStream<String, String> stream) {
    try {
      return stream.getPendingInfo(consumerGroup).getTotal();
    } catch (RedisException e) {
      return 0; // no stream or no group yet
    }
  }
}
