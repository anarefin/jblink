package com.jblink.ledger.queue.scheduler;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Optional;
import org.springframework.scheduling.support.CronExpression;

/**
 * The self-reconciliation schedule (jledger 12, D-112.1): a Spring six-field cron ({@code
 * ledger.self-recon.cron}, default {@value #DEFAULT_CRON}: 00:30 every day) read in each tenant's
 * own timezone ({@link com.jblink.ledger.service.domain.TenantTimezone}), so {@code 0 30 0 * * *}
 * is 00:30 in Dhaka for a Dhaka tenant and 00:30 in New York for a New York one, daylight saving
 * included.
 */
public final class SelfReconSchedule {

  public static final String DEFAULT_CRON = "0 30 0 * * *";

  private final CronExpression cron;

  private SelfReconSchedule(CronExpression cron) {
    this.cron = cron;
  }

  /**
   * Parses {@code cron}.
   *
   * @throws IllegalArgumentException when {@code cron} is not a valid six-field cron expression
   */
  public static SelfReconSchedule of(String cron) {
    return new SelfReconSchedule(CronExpression.parse(cron));
  }

  /**
   * The latest fire in {@code (after, now]} for a tenant in {@code zone}, if any. A worker calls
   * this each tick with its previous tick time as {@code after}, so it sees every fire once; if it
   * was down over several fires, only the latest is run.
   */
  public Optional<Instant> dueFire(ZoneId zone, Instant after, Instant now) {
    Instant latest = null;
    ZonedDateTime next = cron.next(after.atZone(zone));
    while (next != null && !next.toInstant().isAfter(now)) {
      latest = next.toInstant();
      next = cron.next(next);
    }
    return Optional.ofNullable(latest);
  }
}
