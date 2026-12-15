package com.jblink.ledger.security.service;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** 07 §6, 09 §1.1: how {@code rps} and {@code burst} complete each other. */
class RateLimitTest {

  @Test
  void unsetMeansJblinksEffectivelyUnlimitedDefault() {
    assertThat(RateLimit.of(null, null)).isEmpty();
  }

  @Test
  void onlyBurstSetMeansRpsIsHalfTheBurst() {
    assertThat(RateLimit.of(null, 10L)).contains(new RateLimit(5.0, 10));
  }

  @Test
  void onlyRpsSetMeansBurstIsTwiceTheRps() {
    assertThat(RateLimit.of(100.0, null)).contains(new RateLimit(100.0, 200));
    assertThat(RateLimit.of(0.5, null)).contains(new RateLimit(0.5, 1));
  }

  @Test
  void bothSetAreTakenAsTheyAre() {
    // TestRateLimitMiddleware "Rate limiting enabled": rps 100, burst 10.
    assertThat(RateLimit.of(100.0, 10L)).contains(new RateLimit(100.0, 10));
  }
}
