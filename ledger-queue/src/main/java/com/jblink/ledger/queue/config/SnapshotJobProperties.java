package com.jblink.ledger.queue.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * The per-tenant EOD job under {@code ledger.snapshots.*} (ticket 31; 03 §12, 09 §5; jledger 17).
 * It runs with the partition worker ({@code worker} profile).
 *
 * @param enabled whether the scheduled job runs at all
 * @param cron when each tenant's day closes: a daily Spring cron expression read in the tenant's
 *     timezone; its latest fire closes the tenant-local day before it (D-117.1)
 * @param tick how often each worker checks for a due business date
 * @param batchSize balances per database transaction
 * @param lockAtMostFor how long the ShedLock lock survives a node that died mid-run
 * @param lockAtLeastFor how long the lock is kept after a quick run; a closed business date is
 *     never run twice anyway (unique per tenant in {@code eod_runs})
 * @param maxCatchUpDays the most unclosed business dates one tenant catches up after an outage; an
 *     older gap is logged (WARN) and counted in {@code ledger.eod.skipped_dates}
 */
@ConfigurationProperties("ledger.snapshots")
public record SnapshotJobProperties(
    @DefaultValue("true") boolean enabled,
    @DefaultValue("0 0 0 * * *") String cron,
    @DefaultValue("1m") Duration tick,
    @DefaultValue("1000") int batchSize,
    @DefaultValue("1h") Duration lockAtMostFor,
    @DefaultValue("30s") Duration lockAtLeastFor,
    @DefaultValue("31") int maxCatchUpDays) {

  public SnapshotJobProperties {
    org.springframework.scheduling.support.CronExpression.parse(cron);
    if (tick.isNegative() || tick.isZero()) {
      throw new IllegalArgumentException("ledger.snapshots.tick must be positive");
    }
    if (maxCatchUpDays < 1) {
      throw new IllegalArgumentException("ledger.snapshots.max-catch-up-days must be >= 1");
    }
    if (batchSize < 1) {
      throw new IllegalArgumentException("ledger.snapshots.batch-size must be >= 1");
    }
    if (lockAtLeastFor.isNegative() || lockAtMostFor.compareTo(lockAtLeastFor) < 0) {
      throw new IllegalArgumentException(
          "ledger.snapshots.lock-at-most-for must be >= lock-at-least-for >= 0");
    }
  }
}
