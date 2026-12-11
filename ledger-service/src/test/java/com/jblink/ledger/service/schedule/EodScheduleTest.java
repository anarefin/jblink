package com.jblink.ledger.service.schedule;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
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

  static final ZoneId SANTIAGO = ZoneId.of("America/Santiago");

  @Test
  void aCronLaterInTheDayClosesTheLastFullLocalDayBeforeIt() {
    EodSchedule late = EodSchedule.of("0 30 23 * * *");
    // 23:30 on 10 March in UTC: 10 March is not over yet, so the last full day is 9 March.
    assertThat(late.due(ZoneId.of("UTC"), Instant.parse("2026-03-10T23:31:00Z"), LONG_AGO))
        .contains(LocalDate.parse("2026-03-09"));
    EodSchedule morning = EodSchedule.of("0 0 6 * * *");
    assertThat(morning.due(ZoneId.of("UTC"), Instant.parse("2026-03-10T06:00:00Z"), LONG_AGO))
        .contains(LocalDate.parse("2026-03-09"));
  }

  @Test
  void lastFullDayBeforeACutoffIsTheDayThatEndedAtOrBeforeIt() {
    ZoneId utc = ZoneId.of("UTC");
    assertThat(EodSchedule.lastFullDayBefore(Instant.parse("2026-03-11T00:00:00Z"), utc))
        .isEqualTo(LocalDate.parse("2026-03-10"));
    assertThat(EodSchedule.lastFullDayBefore(Instant.parse("2026-03-10T23:59:59Z"), utc))
        .isEqualTo(LocalDate.parse("2026-03-09"));
    // Santiago skips 00:00-01:00 on 6 Sep 2026: that day starts at 01:00 local (04:00Z).
    assertThat(EodSchedule.lastFullDayBefore(Instant.parse("2026-09-06T04:00:00Z"), SANTIAGO))
        .isEqualTo(LocalDate.parse("2026-09-05"));
    assertThat(EodSchedule.lastFullDayBefore(Instant.parse("2026-09-06T03:59:59Z"), SANTIAGO))
        .isEqualTo(LocalDate.parse("2026-09-04"));
  }

  @Test
  void anOutageOfSeveralDaysCatchesUpEveryUnclosedDateInOrder() {
    EodSchedule.Due due =
        midnight.dueDates(
            ZoneId.of("UTC"),
            Instant.parse("2026-03-14T08:00:00Z"),
            LONG_AGO,
            LocalDate.parse("2026-03-09"),
            31);
    assertThat(due.dates())
        .containsExactly(
            LocalDate.parse("2026-03-10"),
            LocalDate.parse("2026-03-11"),
            LocalDate.parse("2026-03-12"),
            LocalDate.parse("2026-03-13"));
    assertThat(due.skipped()).isZero();
  }

  @Test
  void aClosedLatestDateLeavesNothingDue() {
    EodSchedule.Due due =
        midnight.dueDates(
            ZoneId.of("UTC"),
            Instant.parse("2026-03-14T08:00:00Z"),
            LONG_AGO,
            LocalDate.parse("2026-03-13"),
            31);
    assertThat(due.dates()).isEmpty();
  }

  @Test
  void aGapLongerThanTheMaxClosesOnlyTheLatestMaxDatesAndCountsTheRest() {
    EodSchedule.Due due =
        midnight.dueDates(
            ZoneId.of("UTC"),
            Instant.parse("2026-03-14T08:00:00Z"),
            LONG_AGO,
            LocalDate.parse("2026-03-01"),
            3);
    assertThat(due.dates())
        .containsExactly(
            LocalDate.parse("2026-03-11"),
            LocalDate.parse("2026-03-12"),
            LocalDate.parse("2026-03-13"));
    assertThat(due.skipped()).isEqualTo(9);
  }

  @Test
  void aNewTenantStartsWithTheDayItWasCreatedOn() {
    EodSchedule.Due due =
        midnight.dueDates(
            ZoneId.of("UTC"),
            Instant.parse("2026-03-12T08:00:00Z"),
            Instant.parse("2026-03-10T15:00:00Z"),
            null,
            31);
    assertThat(due.dates())
        .containsExactly(LocalDate.parse("2026-03-10"), LocalDate.parse("2026-03-11"));
  }

  @Test
  void theDstSkippedMidnightInSantiagoStillClosesEveryBusinessDate() {
    // 2026-09-06 00:00 does not exist in Santiago (clocks go 23:59:59 -> 01:00). Through the
    // transition, with only 4 Sep closed, 5 Sep is due once 6 Sep has started, and 6 Sep the day
    // after: no business date is lost.
    List<LocalDate> on6th =
        midnight
            .dueDates(
                SANTIAGO,
                Instant.parse("2026-09-06T12:00:00Z"),
                LONG_AGO,
                LocalDate.parse("2026-09-04"),
                31)
            .dates();
    assertThat(on6th).containsExactly(LocalDate.parse("2026-09-05"));
    List<LocalDate> on7th =
        midnight
            .dueDates(
                SANTIAGO,
                Instant.parse("2026-09-07T12:00:00Z"),
                LONG_AGO,
                LocalDate.parse("2026-09-04"),
                31)
            .dates();
    assertThat(on7th).containsExactly(LocalDate.parse("2026-09-05"), LocalDate.parse("2026-09-06"));
  }

  @Test
  void theDstRepeatedHourInSantiagoClosesTheDayOnce() {
    // The last hour of 3 April 2027 comes twice (clocks go back from 00:00 to 23:00).
    List<LocalDate> dates =
        midnight
            .dueDates(
                SANTIAGO,
                Instant.parse("2027-04-04T12:00:00Z"),
                LONG_AGO,
                LocalDate.parse("2027-04-01"),
                31)
            .dates();
    assertThat(dates).containsExactly(LocalDate.parse("2027-04-02"), LocalDate.parse("2027-04-03"));
  }
}
