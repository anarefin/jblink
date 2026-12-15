package com.jblink.ledger.queue.scheduler;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code ledger.queue.delayed.*}: the delay mover (04 §3.1, §5; ADR 0001).
 *
 * @param moveInterval how often the mover looks for due entries
 * @param batchSize the most entries one script call moves; a tick repeats while batches are full
 * @param leaderLease how long one tick may hold the mover's leader lock before it expires
 */
@ConfigurationProperties("ledger.queue.delayed")
public record DelayedQueueProperties(
    @DefaultValue("500ms") Duration moveInterval,
    @DefaultValue("500") int batchSize,
    @DefaultValue("10s") Duration leaderLease) {

  public DelayedQueueProperties {
    if (moveInterval.isNegative() || moveInterval.isZero()) {
      throw new IllegalArgumentException("ledger.queue.delayed.move-interval must be positive");
    }
    if (leaderLease.compareTo(moveInterval) <= 0) {
      throw new IllegalArgumentException(
          "ledger.queue.delayed.leader-lease must be longer than the move interval");
    }
    if (batchSize < 1) {
      throw new IllegalArgumentException("ledger.queue.delayed.batch-size must be >= 1");
    }
  }
}
