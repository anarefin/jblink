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
}
