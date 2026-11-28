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
 * @param tenantSettingsTtl how long a tenant's {@code settings.rate_limit} is cached per instance
 * @param authFailures the pre-authentication limit on refused credentials per client address
 */
@ConfigurationProperties("ledger.rate-limit")
public record RateLimitProperties(
    @Nullable Double rps,
    @Nullable Long burst,
    @DefaultValue("3h") Duration bucketExpiry,
    @DefaultValue("30s") Duration tenantSettingsTtl,
    @DefaultValue AuthFailures authFailures) {

  /**
   * {@code ledger.rate-limit.auth-failures.*}: at most {@code limit} refused authentications (401)
   * per client address per {@code period}, refilled evenly; over it the address gets 429 before any
   * credential is checked. {@code limit=0} turns it off.
   *
   * @param limit failures allowed per period (and the burst)
   * @param period the refill window
   */
  public record AuthFailures(@DefaultValue("20") long limit, @DefaultValue("1m") Duration period) {

    /** The bucket; empty when switched off. */
    public Optional<RateLimit> rateLimit() {
      if (limit <= 0 || period.isZero() || period.isNegative()) {
        return Optional.empty();
      }
      return Optional.of(new RateLimit(limit * 1_000_000_000.0 / period.toNanos(), limit));
    }
  }

  /** The global limit; empty means effectively unlimited. */
  public Optional<RateLimit> global() {
    return RateLimit.of(rps, burst);
  }
}
