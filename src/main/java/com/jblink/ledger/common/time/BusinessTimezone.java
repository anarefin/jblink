package com.jblink.ledger.common.time;

import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import org.jspecify.annotations.Nullable;

/**
 * The ledger's business timezone: the IANA zone in which the daily jobs (self-reconciliation, EOD
 * snapshots) find the day boundary and EOD business dates are counted. One per deployment,
 * configured by {@value #PROPERTY} (environment {@value #ENV}); {@code UTC} when unset or blank.
 *
 * <p>This type has no Spring dependency: the application declares it as a bean, typically from
 * {@code ledger.business.timezone: ${JBLINK_TIMEZONE:UTC}} in {@code application.yml}, with {@link
 * #of(String)}.
 *
 * @param zone the zone; never null
 */
public record BusinessTimezone(ZoneId zone) {

  /** The Spring property that configures the zone. */
  public static final String PROPERTY = "ledger.business.timezone";

  /** The environment variable the property defaults from. */
  public static final String ENV = "JBLINK_TIMEZONE";

  /** The zone used when nothing is configured. */
  public static final ZoneId DEFAULT_ZONE = ZoneOffset.UTC;

  /** {@code UTC}. */
  public static final BusinessTimezone UTC = new BusinessTimezone(DEFAULT_ZONE);

  public BusinessTimezone {
    if (zone == null) {
      throw new IllegalArgumentException("business timezone must not be null");
    }
  }

  /**
   * The zone named by {@code zoneId}, an IANA zone ID such as {@code Asia/Dhaka} (or an offset such
   * as {@code UTC} or {@code +06:00}). Null or blank gives {@link #UTC}.
   *
   * @throws IllegalArgumentException when {@code zoneId} names no zone
   */
  public static BusinessTimezone of(@Nullable String zoneId) {
    if (zoneId == null || zoneId.isBlank()) {
      return UTC;
    }
    try {
      return new BusinessTimezone(ZoneId.of(zoneId.strip()));
    } catch (DateTimeException e) {
      throw new IllegalArgumentException(
          PROPERTY + " (" + ENV + ") is not a timezone ID: " + zoneId, e);
    }
  }

  /** The zone's ID, as configured (e.g. {@code Asia/Dhaka}). */
  public String id() {
    return zone.getId();
  }

  /** The business date {@code instant} falls on. */
  public LocalDate businessDate(Instant instant) {
    return LocalDate.ofInstant(instant, zone);
  }

  /** The instant the business date {@code date} starts (its first instant in the zone). */
  public Instant startOf(LocalDate date) {
    return date.atStartOfDay(zone).toInstant();
  }

  /** The instant the business date {@code date} ends: the start of the next date (exclusive). */
  public Instant endOf(LocalDate date) {
    return startOf(date.plusDays(1));
  }
}
