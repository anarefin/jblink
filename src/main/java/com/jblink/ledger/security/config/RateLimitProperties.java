package com.jblink.ledger.security.config;

import com.jblink.ledger.security.service.RateLimit;
import java.time.Duration;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code ledger.rate-limit.*} (07 §6, 09 §1.1: {@code JBLINK_RATE_LIMIT_RPS}, {@code
 * JBLINK_RATE_LIMIT_BURST}, {@code JBLINK_RATE_LIMIT_CLEANUP_INTERVAL_SEC}).
 *
 * @param rps tokens refilled per second; see {@link RateLimit#of} for the defaults
 * @param burst bucket capacity
 * @param bucketExpiry how long an idle bucket is kept in Redis
 */
@ConfigurationProperties("ledger.rate-limit")
public record RateLimitProperties(
    @Nullable Double rps, @Nullable Long burst, @DefaultValue("3h") Duration bucketExpiry) {

  /** The limit of every caller; empty means effectively unlimited. */
  public Optional<RateLimit> global() {
    return RateLimit.of(rps, burst);
  }
}
