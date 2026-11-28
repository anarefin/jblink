package com.jblink.ledger.service.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code ledger.recovery.*} (09 §1.1; 04 §5, §6): stuck-transaction recovery and the sweeper of
 * overdue delayed work. Both jobs run with the partition worker (the {@code worker} profile).
 *
 * @param enabled run the leader-elected recovery and sweeper jobs on worker instances
 * @param interval how often the recovery job runs
 * @param stuckThreshold a QUEUED parent older than this with no child is stuck
 * @param batchSize stuck rows replayed per tenant and run, oldest first
 * @param maxAttempts recovery attempts before a stuck row is rejected
 * @param minimumThreshold the smallest {@code threshold} {@code POST /transactions/recover} takes
 * @param sweepInterval how often the sweeper runs
 * @param scheduledGrace a SCHEDULED parent overdue by more than this with no child is re-enqueued
 * @param sweepBatchSize overdue rows re-enqueued per tenant and sweep
 * @param reenqueueCooldown a row the sweeper re-enqueued is not re-enqueued again for this long, so
 *     a backlog is not flooded with copies of the same task (a Redis loss clears the marker too)
 */
@ConfigurationProperties("ledger.recovery")
public record RecoveryProperties(
    @DefaultValue("true") boolean enabled,
    @DefaultValue("30m") Duration interval,
    @DefaultValue("2h") Duration stuckThreshold,
    @DefaultValue("100") int batchSize,
    @DefaultValue("3") int maxAttempts,
    @DefaultValue("2m") Duration minimumThreshold,
    @DefaultValue("1m") Duration sweepInterval,
    @DefaultValue("2m") Duration scheduledGrace,
    @DefaultValue("100") int sweepBatchSize,
    @DefaultValue("10m") Duration reenqueueCooldown) {

  public RecoveryProperties {
    for (Duration d :
        new Duration[] {
          interval, stuckThreshold, minimumThreshold, sweepInterval, reenqueueCooldown
        }) {
      if (d.isNegative() || d.isZero()) {
        throw new IllegalArgumentException("ledger.recovery durations must be positive");
      }
    }
    if (scheduledGrace.isNegative()) {
      throw new IllegalArgumentException("ledger.recovery.scheduled-grace must not be negative");
    }
    if (batchSize < 1 || sweepBatchSize < 1 || maxAttempts < 1) {
      throw new IllegalArgumentException(
          "ledger.recovery batch sizes and max-attempts must be >= 1");
    }
  }
}
