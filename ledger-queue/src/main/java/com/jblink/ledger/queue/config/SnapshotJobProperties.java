package com.jblink.ledger.queue.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * The daily balance-snapshot job under {@code ledger.snapshots.*} (ticket 31; 03 §12, 09 §5). It
 * runs with the partition worker ({@code worker} profile).
 *
 * @param enabled whether the scheduled job runs at all
 * @param cron when it runs, a Spring cron expression evaluated in UTC
 * @param batchSize balances per database transaction
 * @param lockAtMostFor how long the ShedLock lock survives a node that died mid-run
 * @param lockAtLeastFor how long the lock is kept after a quick run, so a node with a skewed clock
 *     cannot run the same day again
 */
@ConfigurationProperties("ledger.snapshots")
public record SnapshotJobProperties(
    @DefaultValue("true") boolean enabled,
    @DefaultValue("0 0 0 * * *") String cron,
    @DefaultValue("1000") int batchSize,
    @DefaultValue("1h") Duration lockAtMostFor,
    @DefaultValue("5m") Duration lockAtLeastFor) {

  public SnapshotJobProperties {
    if (batchSize < 1) {
      throw new IllegalArgumentException("ledger.snapshots.batch-size must be >= 1");
    }
    if (lockAtLeastFor.isNegative() || lockAtMostFor.compareTo(lockAtLeastFor) < 0) {
      throw new IllegalArgumentException(
          "ledger.snapshots.lock-at-most-for must be >= lock-at-least-for >= 0");
    }
  }
}
