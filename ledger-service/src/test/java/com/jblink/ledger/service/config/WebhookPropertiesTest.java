package com.jblink.ledger.service.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import org.junit.jupiter.api.Test;

/** 08 §1: exponential backoff from 1 s, capped at 1 h. */
class WebhookPropertiesTest {

  final WebhookProperties defaults =
      new WebhookProperties(
          Duration.ofSeconds(5),
          Duration.ofSeconds(30),
          10,
          Duration.ofSeconds(1),
          Duration.ofHours(1));

  @Test
  void theBackoffDoublesFromOneSecond() {
    assertThat(defaults.backoff(1)).isEqualTo(Duration.ofSeconds(1));
    assertThat(defaults.backoff(2)).isEqualTo(Duration.ofSeconds(2));
    assertThat(defaults.backoff(9)).isEqualTo(Duration.ofSeconds(256));
  }

  @Test
  void theBackoffIsCappedAtOneHour() {
    assertThat(defaults.backoff(13)).isEqualTo(Duration.ofHours(1));
    assertThat(defaults.backoff(100)).isEqualTo(Duration.ofHours(1));
  }
}
