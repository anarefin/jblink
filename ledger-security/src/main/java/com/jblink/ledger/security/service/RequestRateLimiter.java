package com.jblink.ledger.security.service;

import java.time.Duration;
import java.util.Optional;

/** Takes, looks for, or returns one token in the bucket under {@code key} (07 §6). */
public interface RequestRateLimiter {

  /**
   * Consumes one token.
   *
   * @return empty when the request may proceed, else how long until a token is available
   */
  Optional<Duration> tryAcquire(String key, RateLimit limit);

  /**
   * Checks for a token without consuming it.
   *
   * @return empty when a token is available, else how long until one is
   */
  Optional<Duration> peek(String key, RateLimit limit);

  /** Returns one token taken by {@link #tryAcquire}, never filling the bucket beyond its burst. */
  void refund(String key, RateLimit limit);
}
