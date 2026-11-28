package com.jblink.ledger.common.util;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import org.junit.jupiter.api.Test;

/** Go {@code time.ParseDuration} and {@code Duration.String} (05 §5 {@code ?threshold=}). */
class GoDurationsTest {

  @Test
  void parsesGoStyleDurations() {
    assertThat(GoDurations.parse("5m")).isEqualTo(Duration.ofMinutes(5));
    assertThat(GoDurations.parse("2h")).isEqualTo(Duration.ofHours(2));
    assertThat(GoDurations.parse("1h30m")).isEqualTo(Duration.ofMinutes(90));
    assertThat(GoDurations.parse("1.5h")).isEqualTo(Duration.ofMinutes(90));
    assertThat(GoDurations.parse("300ms")).isEqualTo(Duration.ofMillis(300));
    assertThat(GoDurations.parse("10us")).isEqualTo(Duration.ofNanos(10_000));
    assertThat(GoDurations.parse("10µs")).isEqualTo(Duration.ofNanos(10_000));
    assertThat(GoDurations.parse("7ns")).isEqualTo(Duration.ofNanos(7));
    assertThat(GoDurations.parse("-1m")).isEqualTo(Duration.ofMinutes(-1));
    assertThat(GoDurations.parse("+.5s")).isEqualTo(Duration.ofMillis(500));
    assertThat(GoDurations.parse("0")).isEqualTo(Duration.ZERO);
  }

  @Test
  void refusesWhatGoRefuses() {
    for (String bad : new String[] {"", "bogus", "5", "5x", "m", "1h-5m", ".s", "1.2.3s"}) {
      assertThatThrownBy(() -> GoDurations.parse(bad))
          .as(bad)
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessageStartingWith("time: ");
    }
  }

  @Test
  void formatsAsGoDoes() {
    assertThat(GoDurations.format(Duration.ofHours(24))).isEqualTo("24h0m0s");
    assertThat(GoDurations.format(Duration.ofMinutes(5))).isEqualTo("5m0s");
    assertThat(GoDurations.format(Duration.ofMinutes(2))).isEqualTo("2m0s");
    assertThat(GoDurations.format(Duration.ofMillis(1500))).isEqualTo("1.5s");
    assertThat(GoDurations.format(Duration.ofMillis(300))).isEqualTo("300ms");
    assertThat(GoDurations.format(Duration.ofNanos(1500))).isEqualTo("1.5µs");
    assertThat(GoDurations.format(Duration.ofNanos(7))).isEqualTo("7ns");
    assertThat(GoDurations.format(Duration.ZERO)).isEqualTo("0s");
    assertThat(GoDurations.format(Duration.ofSeconds(-90))).isEqualTo("-1m30s");
    assertThat(GoDurations.format(Duration.ofSeconds(3723))).isEqualTo("1h2m3s");
  }
}
