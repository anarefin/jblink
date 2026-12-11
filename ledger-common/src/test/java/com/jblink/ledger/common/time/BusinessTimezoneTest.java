package com.jblink.ledger.common.time;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

class BusinessTimezoneTest {

  @Test
  void unsetOrBlankIsUtc() {
    assertThat(BusinessTimezone.of(null).zone()).isEqualTo(ZoneOffset.UTC);
    assertThat(BusinessTimezone.of("  ")).isEqualTo(BusinessTimezone.UTC);
  }

  @Test
  void parsesAnIanaZone() {
    BusinessTimezone dhaka = BusinessTimezone.of(" Asia/Dhaka ");
    assertThat(dhaka.zone()).isEqualTo(ZoneId.of("Asia/Dhaka"));
    assertThat(dhaka.id()).isEqualTo("Asia/Dhaka");
  }

  @Test
  void refusesAnUnknownZone() {
    assertThatThrownBy(() -> BusinessTimezone.of("Mars/Olympus"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining(BusinessTimezone.PROPERTY)
        .hasMessageContaining(BusinessTimezone.ENV);
  }

  @Test
  void findsTheBusinessDateAndItsBounds() {
    BusinessTimezone dhaka = BusinessTimezone.of("Asia/Dhaka"); // UTC+6, no DST
    Instant lateUtc = Instant.parse("2026-03-01T19:00:00Z");
    assertThat(dhaka.businessDate(lateUtc)).isEqualTo(LocalDate.of(2026, 3, 2));
    assertThat(BusinessTimezone.UTC.businessDate(lateUtc)).isEqualTo(LocalDate.of(2026, 3, 1));
    assertThat(dhaka.startOf(LocalDate.of(2026, 3, 2)))
        .isEqualTo(Instant.parse("2026-03-01T18:00:00Z"));
    assertThat(dhaka.endOf(LocalDate.of(2026, 3, 2)))
        .isEqualTo(Instant.parse("2026-03-02T18:00:00Z"));
  }
}
