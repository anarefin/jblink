package com.jblink.ledger.queue.scheduler;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.ZoneId;
import org.junit.jupiter.api.Test;

/** Jledger 12 (D-112.1): the self-recon cron is evaluated in each tenant's timezone. */
class SelfReconScheduleTest {

  static final SelfReconSchedule DAILY = SelfReconSchedule.of("0 30 0 * * *");
  static final ZoneId DHAKA = ZoneId.of("Asia/Dhaka"); // UTC+6, no DST

  @Test
  void theDefaultCronFiresAtHalfPastMidnightDhakaTime() {
    // 00:30 in Dhaka on 11 Dec is 18:30 UTC on 10 Dec.
    Instant before = Instant.parse("2026-12-10T18:29:50Z");
    Instant after = Instant.parse("2026-12-10T18:30:05Z");

    assertThat(DAILY.dueFire(DHAKA, before, after)).contains(Instant.parse("2026-12-10T18:30:00Z"));
  }

  @Test
  void halfPastMidnightUtcIsNotAFireForADhakaTenant() {
    Instant before = Instant.parse("2026-12-11T00:29:50Z");
    Instant after = Instant.parse("2026-12-11T00:30:05Z");

    assertThat(DAILY.dueFire(DHAKA, before, after)).isEmpty();
    assertThat(DAILY.dueFire(ZoneId.of("UTC"), before, after))
        .contains(Instant.parse("2026-12-11T00:30:00Z"));
  }

  @Test
  void aDaylightSavingZoneUsesItsOffsetOnTheDay() {
    ZoneId newYork = ZoneId.of("America/New_York");
    // July: EDT (UTC-4), 00:30 local = 04:30 UTC. December: EST (UTC-5) = 05:30 UTC.
    assertThat(
            DAILY.dueFire(
                newYork,
                Instant.parse("2026-07-01T04:00:00Z"),
                Instant.parse("2026-07-01T05:00:00Z")))
        .contains(Instant.parse("2026-07-01T04:30:00Z"));
    assertThat(
            DAILY.dueFire(
                newYork,
                Instant.parse("2026-12-01T05:00:00Z"),
                Instant.parse("2026-12-01T06:00:00Z")))
        .contains(Instant.parse("2026-12-01T05:30:00Z"));
  }

  @Test
  void aWindowCoveringSeveralFiresReturnsOnlyTheLatest() {
    SelfReconSchedule everyMinute = SelfReconSchedule.of("0 * * * * *");

    assertThat(
            everyMinute.dueFire(
                DHAKA,
                Instant.parse("2026-12-10T10:00:30Z"),
                Instant.parse("2026-12-10T10:03:10Z")))
        .contains(Instant.parse("2026-12-10T10:03:00Z"));
  }

  @Test
  void theWindowExcludesItsStartAndIncludesItsEnd() {
    SelfReconSchedule everyMinute = SelfReconSchedule.of("0 * * * * *");
    Instant fire = Instant.parse("2026-12-10T10:01:00Z");

    assertThat(everyMinute.dueFire(DHAKA, fire, fire.plusSeconds(30))).isEmpty();
    assertThat(everyMinute.dueFire(DHAKA, fire.minusSeconds(30), fire)).contains(fire);
  }

  @Test
  void aFireInTheSantiagoDstGapMovesForwardByTheGap() {
    // 2026-09-06: Santiago skips 00:00-01:00 (-04 -> -03), so 00:30 does not exist that day. The
    // fire moves forward by the gap, to 01:30 local (04:30Z), instead of being lost.
    ZoneId santiago = ZoneId.of("America/Santiago");
    assertThat(
            DAILY.dueFire(
                santiago,
                Instant.parse("2026-09-06T03:00:00Z"),
                Instant.parse("2026-09-06T05:00:00Z")))
        .contains(Instant.parse("2026-09-06T04:30:00Z"));
  }

  @Test
  void aFireInTheRepeatedSantiagoHourRunsOnce() {
    // 2027-04-04: at 00:00 -03 clocks go back to 23:00 -04, so 23:30 on 3 April comes twice.
    SelfReconSchedule lateEvening = SelfReconSchedule.of("0 30 23 * * *");
    ZoneId santiago = ZoneId.of("America/Santiago");
    assertThat(
            lateEvening.dueFire(
                santiago,
                Instant.parse("2027-04-04T02:00:00Z"),
                Instant.parse("2027-04-04T02:45:00Z")))
        .contains(Instant.parse("2027-04-04T02:30:00Z"));
    assertThat(
            lateEvening.dueFire(
                santiago,
                Instant.parse("2027-04-04T02:45:00Z"),
                Instant.parse("2027-04-04T04:00:00Z")))
        .isEmpty();
  }
}
