package com.jblink.ledger.service.schedule;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import org.junit.jupiter.api.Test;

/** Jledger 17: which business date a tenant's EOD cron has made due, in the tenant's timezone. */
class EodScheduleTest {

  static final Instant LONG_AGO = Instant.parse("2000-01-01T00:00:00Z");
  final EodSchedule midnight = EodSchedule.of("0 0 0 * * *");

  @Test
  void justAfterLocalMidnightThePreviousLocalDayIsDue() {
    // 2026-03-10T18:00:30Z is 00:00:30 on 11 March in Dhaka (UTC+6), still 10 March in UTC.
    assertThat(
            midnight.due(ZoneId.of("Asia/Dhaka"), Instant.parse("2026-03-10T18:00:30Z"), LONG_AGO))
        .contains(LocalDate.parse("2026-03-10"));
    // One minute before Dhaka midnight the last fire closed 9 March.
    assertThat(
            midnight.due(ZoneId.of("Asia/Dhaka"), Instant.parse("2026-03-10T17:59:00Z"), LONG_AGO))
        .contains(LocalDate.parse("2026-03-09"));
  }

  @Test
  void aWesternZoneLagsUtc() {
    // 2026-03-11T03:00:00Z is 23:00 on 10 March in New York (UTC-4 from 8 March, DST).
    assertThat(
            midnight.due(
                ZoneId.of("America/New_York"), Instant.parse("2026-03-11T03:00:00Z"), LONG_AGO))
        .contains(LocalDate.parse("2026-03-09"));
    assertThat(
            midnight.due(
                ZoneId.of("America/New_York"), Instant.parse("2026-03-11T04:00:01Z"), LONG_AGO))
        .contains(LocalDate.parse("2026-03-10"));
  }

  @Test
  void aFireBeforeTheTenantExistedIsNotDue() {
    Instant now = Instant.parse("2026-03-10T18:00:30Z");
    assertThat(midnight.due(ZoneId.of("Asia/Dhaka"), now, Instant.parse("2026-03-10T18:00:10Z")))
        .isEmpty();
  }
}
