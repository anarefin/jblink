package com.jblink.ledger.queue.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code ledger.queue.hot-lane.*} (09 §1.1, 04 §3.6; ruling 8), bound apart from {@link
 * QueueProperties}.
 *
 * @param enabled route contended pairs to the serialized hot lane ({@code
 *     JBLINK_QUEUE_ENABLE_HOT_LANE}); off, every task goes to its partition (D-6). Drain the hot
 *     lane before switching it off: its consumer only runs while this is on
 * @param queueName the hot lane's stream ({@code JBLINK_QUEUE_HOT_QUEUE_NAME})
 * @param concurrency consumers of the hot lane cluster-wide ({@code
 *     JBLINK_QUEUE_HOT_QUEUE_CONCURRENCY}); only 1 is accepted, since a second consumer would
 *     reorder the hot lane's own transactions. Across lanes there is no order (ADR 0008)
 * @param pairTtl how long a pair's activity and contention count live, and a quarter of how long
 *     its state lives ({@code JBLINK_QUEUE_HOT_PAIR_TTL}); a {@code Duration}, never multiplied by
 *     a unit (D-6)
 * @param lockContentionThreshold lock failures within {@code pairTtl} that promote a pair ({@code
 *     JBLINK_QUEUE_HOT_PAIR_LOCK_CONTENTION_THRESHOLD})
 */
@ConfigurationProperties("ledger.queue.hot-lane")
public record HotLaneProperties(
    @DefaultValue("false") boolean enabled,
    @DefaultValue("ledger:q:txn:hot") String queueName,
    @DefaultValue("1") int concurrency,
    @DefaultValue("5m") Duration pairTtl,
    @DefaultValue("3") int lockContentionThreshold) {

  public HotLaneProperties {
    if (queueName.isBlank()) {
      throw new IllegalArgumentException("ledger.queue.hot-lane.queue-name must be set");
    }
    if (concurrency != 1) {
      throw new IllegalArgumentException(
          "ledger.queue.hot-lane.concurrency must be 1: the hot lane is serialized (D-4)");
    }
    if (pairTtl.isNegative() || pairTtl.isZero()) {
      throw new IllegalArgumentException("ledger.queue.hot-lane.pair-ttl must be positive");
    }
    if (lockContentionThreshold < 1) {
      throw new IllegalArgumentException(
          "ledger.queue.hot-lane.lock-contention-threshold must be >= 1");
    }
  }

  /** The state key's TTL: 4 × {@link #pairTtl()} (04 §3.6). */
  public Duration stateTtl() {
    return pairTtl.multipliedBy(4);
  }

  /** The defaults with the lane on, for tests and tools. */
  public static HotLaneProperties enabledDefaults() {
    return new HotLaneProperties(true, "ledger:q:txn:hot", 1, Duration.ofMinutes(5), 3);
  }
}
