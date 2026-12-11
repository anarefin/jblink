package com.jblink.ledger.service.schedule;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.scheduling.support.CronExpression;

/**
 * A tenant's EOD schedule (jledger 17, D-117.1): the cron {@code ledger.snapshots.cron} read in the
 * tenant's timezone. A fire closes the last full tenant-local day that ended at or before it
 * ({@link #lastFullDayBefore}), whatever time of day the cron names: with the default {@code 0 0 0
 * * * *}, the day that ended at the last local midnight.
 *
 * <p>Due dates are keyed by business date, not by fire: every business date after the last closed
 * one, up to the one the latest fire closes, is due ({@link #dueDates}). An outage over several
 * fires, or a fire that daylight saving skipped (e.g. midnight on 2026-09-06 in Santiago), loses no
 * business date.
 */
public final class EodSchedule {

  /** The lookbacks tried, in days, for the latest fire of a cron that may fire rarely. */
  private static final int[] LOOKBACK_DAYS = {2, 8, 32, 400};

  /** The business dates to close now, oldest first, and how many older ones were left out. */
  public record Due(List<LocalDate> dates, long skipped) {}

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
   * The last tenant-local day that ended at or before {@code cutoff}: the latest {@code D} whose
   * next day starts (in {@code zone}, daylight saving included) at or before {@code cutoff}.
   */
  public static LocalDate lastFullDayBefore(Instant cutoff, ZoneId zone) {
    LocalDate day = cutoff.atZone(zone).toLocalDate();
    while (day.atStartOfDay(zone).toInstant().isAfter(cutoff)) {
      day = day.minusDays(1);
    }
    return day.minusDays(1);
  }

  /**
   * The instant business date {@code date} ends in {@code zone}: the start of the next local day.
   * The EOD snapshot of {@code date} and the export's transaction cut of it both stop here.
   */
  public static Instant endOf(LocalDate date, ZoneId zone) {
    return date.plusDays(1).atStartOfDay(zone).toInstant();
  }

  /**
   * The business date the latest fire at or before {@code now} in {@code zone} closes, unless that
   * fire is before {@code notBefore} (the tenant did not exist yet) or there was none.
   */
  public Optional<LocalDate> due(ZoneId zone, Instant now, Instant notBefore) {
    Optional<Instant> last = latestFire(zone, now);
    if (last.isEmpty() || last.get().isBefore(notBefore)) {
      return Optional.empty();
    }
    return Optional.of(lastFullDayBefore(last.get(), zone));
  }

  /**
   * Every business date due at {@code now}: from the day after {@code lastClosed} (or, for a tenant
   * with none, the first date a fire at or after {@code notBefore} closes) to the date the latest
   * fire closes, oldest first. At most {@code maxDays} dates are returned, the latest ones; {@link
   * Due#skipped} counts the older ones left out.
   */
  public Due dueDates(
      ZoneId zone, Instant now, Instant notBefore, @Nullable LocalDate lastClosed, int maxDays) {
    if (maxDays < 1) {
      throw new IllegalArgumentException("maxDays must be >= 1");
    }
    Optional<LocalDate> latest = due(zone, now, notBefore);
    if (latest.isEmpty()) {
      return new Due(List.of(), 0);
    }
    LocalDate first;
    if (lastClosed != null) {
      first = lastClosed.plusDays(1);
    } else {
      Optional<Instant> firstFire = firstFireFrom(zone, notBefore);
      if (firstFire.isEmpty()) {
        return new Due(List.of(), 0);
      }
      first = lastFullDayBefore(firstFire.get(), zone);
    }
    if (first.isAfter(latest.get())) {
      return new Due(List.of(), 0);
    }
    long total = ChronoUnit.DAYS.between(first, latest.get()) + 1;
    long skipped = Math.max(0, total - maxDays);
    List<LocalDate> dates = new ArrayList<>();
    for (LocalDate d = first.plusDays(skipped); !d.isAfter(latest.get()); d = d.plusDays(1)) {
      dates.add(d);
    }
    return new Due(List.copyOf(dates), skipped);
  }

  /**
   * The latest fire at or before {@code now} in {@code zone}, if any within about a year. Fires are
   * read on the local wall clock and then placed in {@code zone}, so a fire in a daylight-saving
   * gap moves forward by the gap's length instead of not happening, and one in a repeated hour
   * happens once (at the earlier offset).
   */
  private Optional<Instant> latestFire(ZoneId zone, Instant now) {
    LocalDateTime local = LocalDateTime.ofInstant(now, zone);
    for (int days : LOOKBACK_DAYS) {
      Instant last = null;
      for (LocalDateTime next = cron.next(local.minusDays(days + 1L));
          next != null;
          next = cron.next(next)) {
        Instant at = next.atZone(zone).toInstant();
        if (at.isAfter(now)) {
          break;
        }
        last = at;
      }
      if (last != null) {
        return Optional.of(last);
      }
    }
    return Optional.empty();
  }

  /** The first fire at or after {@code at} in {@code zone}, read as in {@link #latestFire}. */
  private Optional<Instant> firstFireFrom(ZoneId zone, Instant at) {
    LocalDateTime local = LocalDateTime.ofInstant(at, zone).minusDays(1);
    for (LocalDateTime next = cron.next(local); next != null; next = cron.next(next)) {
      Instant fire = next.atZone(zone).toInstant();
      if (!fire.isBefore(at)) {
        return Optional.of(fire);
      }
    }
    return Optional.empty();
  }
}
