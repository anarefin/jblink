package com.jblink.ledger.queue.config;

import java.time.Duration;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code ledger.queue.*} (09 §1.1). Later queue tickets add their settings here.
 *
 * @param numberOfQueues the partition count N of {@code ledger:q:txn:{1..N}} ({@code
 *     JBLINK_QUEUE_NUMBER_OF_QUEUES}); changing it moves sources between partitions, so drain the
 *     queues first
 * @param worker the partition worker (ticket 14)
 */
@ConfigurationProperties("ledger.queue")
public record QueueProperties(@DefaultValue("20") int numberOfQueues, @DefaultValue Worker worker) {

  public QueueProperties {
    if (numberOfQueues < 1) {
      throw new IllegalArgumentException("ledger.queue.number-of-queues must be >= 1");
    }
  }

  /**
   * {@code ledger.queue.worker.*}: the partition consumers (04 §3.3, §4; D-4). On under the {@code
   * worker} profile.
   *
   * @param enabled run partition consumers on this instance
   * @param instanceId this instance's name in the worker registry and as stream consumer; a random
   *     one when unset
   * @param consumerGroup the one consumer group of every partition stream
   * @param visibilityTimeout how long a delivered, unacknowledged message stays with its consumer
   *     before {@code XAUTOCLAIM} redelivers it
   * @param pollTimeout how long one {@code XREADGROUP} blocks; also bounds how fast a consumer
   *     notices a stop
   * @param rebalanceInterval how often this instance heartbeats and re-balances its leases
   * @param heartbeatTtl an instance whose heartbeat is older is no longer counted as live
   * @param shutdownTimeout how long a graceful stop waits for in-progress messages
   */
  public record Worker(
      @DefaultValue("false") boolean enabled,
      @Nullable String instanceId,
      @DefaultValue("ledger-workers") String consumerGroup,
      @DefaultValue("30s") Duration visibilityTimeout,
      @DefaultValue("1s") Duration pollTimeout,
      @DefaultValue("5s") Duration rebalanceInterval,
      @DefaultValue("15s") Duration heartbeatTtl,
      @DefaultValue("30s") Duration shutdownTimeout) {

    public Worker {
      if (consumerGroup.isBlank()) {
        throw new IllegalArgumentException("ledger.queue.worker.consumer-group must be set");
      }
      for (Duration d :
          new Duration[] {
            visibilityTimeout, pollTimeout, rebalanceInterval, heartbeatTtl, shutdownTimeout
          }) {
        if (d.isNegative() || d.isZero()) {
          throw new IllegalArgumentException("ledger.queue.worker durations must be positive");
        }
      }
    }

    /**
     * The consumer name of this node's workers: {@code instance-id}, or when it is not set a random
     * {@code worker-<uuid>}, drawn per call.
     */
    public String resolvedInstanceId() {
      return instanceId == null || instanceId.isBlank()
          ? "worker-" + UUID.randomUUID()
          : instanceId;
    }
  }
}
