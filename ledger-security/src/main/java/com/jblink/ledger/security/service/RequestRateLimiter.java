package com.jblink.ledger.security.service;

import java.time.Duration;
import java.util.Optional;

/** Takes one token from the bucket under {@code key} (07 §6). */
public interface RequestRateLimiter {

  /**
   * Consumes one token.
   *
   * @return empty when the request may proceed, else how long until a token is available
   */
  Optional<Duration> tryAcquire(String key, RateLimit limit);
}
