package com.jblink.ledger.service.schedule;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Optional;
import org.springframework.scheduling.support.CronExpression;

/**
 * A tenant's EOD schedule (jledger 17, D-117.1): the daily cron {@code ledger.snapshots.cron} read
 * in the tenant's timezone. Its latest fire at or before now makes the tenant-local day before that
 * fire due: with the default {@code 0 0 0 * * *}, the day that ended at the last local midnight.
 */
public final class EodSchedule {

  /** How far back to look for the latest fire; the cron is daily. */
  private static final int LOOKBACK_DAYS = 2;

  private final CronExpression cron;

  private EodSchedule(CronExpression cron) {
    this.cron = cron;
  }

  /**
   * The schedule of a Spring cron expression.
   *
   * @throws IllegalArgumentException when {@code expression} is not a Spring cron expression
   */
  public static EodSchedule of(String expression) {
    return new EodSchedule(CronExpression.parse(expression));
  }

  /**
   * The business date the latest fire at or before {@code now} in {@code zone} closes, unless that
   * fire is before {@code notBefore} (the tenant did not exist yet) or there was none.
   */
  public Optional<LocalDate> due(ZoneId zone, Instant now, Instant notBefore) {
    ZonedDateTime local = now.atZone(zone);
    ZonedDateTime cursor = local.minusDays(LOOKBACK_DAYS);
    ZonedDateTime last = null;
    for (ZonedDateTime next = cron.next(cursor);
        next != null && !next.isAfter(local);
        next = cron.next(next)) {
      last = next;
    }
    if (last == null || last.toInstant().isBefore(notBefore)) {
      return Optional.empty();
    }
    return Optional.of(last.toLocalDate().minusDays(1));
  }
}
