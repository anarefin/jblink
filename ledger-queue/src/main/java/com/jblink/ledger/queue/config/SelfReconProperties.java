package com.jblink.ledger.queue.config;

import com.jblink.ledger.queue.scheduler.SelfReconSchedule;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * The daily self-reconciliation under {@code ledger.self-recon.*} (jledger 12, D-112.1). It runs on
 * worker instances ({@code worker} profile).
 *
 * @param enabled whether the scheduled job runs at all ({@code POST /admin/self-recon/run} works
 *     either way)
 * @param cron when it runs: a Spring six-field cron (seconds first) evaluated in the business
 *     timezone ({@code ledger.business.timezone}); {@code 0 30 0 * * *} is 00:30 every day, {@code
 *     0 * * * * *} every minute (demos)
 * @param tick how often each worker checks whether the cron fired; a fire runs at most this late
 * @param lockAtMostFor how long the lock survives a worker that died mid-run
 * @param lockAtLeastFor how long the lock outlives a quick run; keep it above {@code tick} plus the
 *     workers' clock skew, so no second worker runs the same fire
 */
@ConfigurationProperties("ledger.self-recon")
public record SelfReconProperties(
    @DefaultValue("true") boolean enabled,
    @DefaultValue(SelfReconSchedule.DEFAULT_CRON) String cron,
    @DefaultValue("15s") Duration tick,
    @DefaultValue("30m") Duration lockAtMostFor,
    @DefaultValue("5m") Duration lockAtLeastFor) {

  public SelfReconProperties {
    try {
      SelfReconSchedule.of(cron);
    } catch (IllegalArgumentException e) {
      throw new IllegalArgumentException(
          "ledger.self-recon.cron is not a valid six-field cron expression: " + cron, e);
    }
    if (tick.isNegative() || tick.isZero()) {
      throw new IllegalArgumentException("ledger.self-recon.tick must be positive");
    }
    if (lockAtLeastFor.compareTo(tick) <= 0 || lockAtMostFor.compareTo(lockAtLeastFor) < 0) {
      throw new IllegalArgumentException(
          "ledger.self-recon.lock-at-most-for must be >= lock-at-least-for > tick");
    }
  }
}
