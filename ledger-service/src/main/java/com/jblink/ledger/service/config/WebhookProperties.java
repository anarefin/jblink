package com.jblink.ledger.service.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code ledger.webhook.*} (08 §1, ticket 26).
 *
 * @param connectTimeout HTTP connect timeout of a delivery
 * @param readTimeout HTTP read timeout of a delivery
 * @param maxAttempts delivery attempts before a webhook is dead-lettered
 * @param backoffBase the delay after the first failed attempt, doubled per attempt
 * @param backoffMax the longest delay between attempts
 */
@ConfigurationProperties("ledger.webhook")
public record WebhookProperties(
    @DefaultValue("5s") Duration connectTimeout,
    @DefaultValue("30s") Duration readTimeout,
    @DefaultValue("10") int maxAttempts,
    @DefaultValue("1s") Duration backoffBase,
    @DefaultValue("1h") Duration backoffMax) {

  public WebhookProperties {
    if (!positive(connectTimeout)
        || !positive(readTimeout)
        || maxAttempts < 1
        || !positive(backoffBase)
        || backoffMax.compareTo(backoffBase) < 0) {
      throw new IllegalArgumentException(
          "ledger.webhook: timeouts and backoff-base must be positive, max-attempts >= 1 and"
              + " backoff-max >= backoff-base");
    }
  }

  /**
   * The delay before attempt {@code failedAttempt + 1}, after failed attempt {@code n} (1-based).
   */
  public Duration backoff(int failedAttempt) {
    int shift = Math.min(Math.max(failedAttempt - 1, 0), 30);
    Duration delay = backoffBase.multipliedBy(1L << shift);
    return delay.compareTo(backoffMax) > 0 ? backoffMax : delay;
  }

  private static boolean positive(Duration d) {
    return !d.isNegative() && !d.isZero();
  }
}
