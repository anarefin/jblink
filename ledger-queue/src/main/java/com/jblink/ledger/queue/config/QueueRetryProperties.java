package com.jblink.ledger.queue.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * The retry and reject settings of {@code ledger.queue.*} (09 §1.1, 04 §3.4, §4; ADR 0002). A
 * record of its own beside {@link QueueProperties}, binding the same prefix, so the queue tickets
 * running in parallel do not all widen one constructor.
 *
 * @param insufficientFundRetries retry an insufficient-funds failure up to {@code maxRetryAttempts}
 *     instead of rejecting it at once ({@code JBLINK_QUEUE_INSUFFICIENT_FUND_RETRIES}); a tenant's
 *     {@code tenants.settings.insufficient_fund_retries} overrides it
 * @param maxRetryAttempts retries of one task before it is rejected ({@code
 *     JBLINK_QUEUE_MAX_RETRY_ATTEMPTS}); 0 retries forever, as in Jblink
 * @param rejectLockContentionImmediately reject at once when the balance locks are contended
 *     ({@code JBLINK_QUEUE_REJECT_LOCK_CONTENTION_IMMEDIATELY})
 * @param partitionRetryInlineMax retries run in place, blocking the partition, before a task moves
 *     to its partition's retry stream
 * @param partitionRetryInlineBackoff the wait before the first inline retry, doubled for each next
 * @param retryBaseDelay the retry stream's backoff base (exponential with jitter)
 * @param retryMaxDelay the retry stream's backoff cap
 * @param retryPollInterval how often a consumer looks for due retries between messages
 * @param tenantSettingsTtl how long a tenant's queue settings are cached per instance
 */
@ConfigurationProperties("ledger.queue")
public record QueueRetryProperties(
    @DefaultValue("false") boolean insufficientFundRetries,
    @DefaultValue("5") int maxRetryAttempts,
    @DefaultValue("false") boolean rejectLockContentionImmediately,
    @DefaultValue("3") int partitionRetryInlineMax,
    @DefaultValue("100ms") Duration partitionRetryInlineBackoff,
    @DefaultValue("1s") Duration retryBaseDelay,
    @DefaultValue("5m") Duration retryMaxDelay,
    @DefaultValue("200ms") Duration retryPollInterval,
    @DefaultValue("30s") Duration tenantSettingsTtl) {

  public QueueRetryProperties {
    if (maxRetryAttempts < 0 || partitionRetryInlineMax < 0) {
      throw new IllegalArgumentException(
          "ledger.queue.max-retry-attempts and partition-retry-inline-max must be >= 0");
    }
    for (Duration d :
        new Duration[] {
          partitionRetryInlineBackoff,
          retryBaseDelay,
          retryMaxDelay,
          retryPollInterval,
          tenantSettingsTtl
        }) {
      if (d.isNegative() || d.isZero()) {
        throw new IllegalArgumentException("ledger.queue retry durations must be positive");
      }
    }
    if (retryMaxDelay.compareTo(retryBaseDelay) < 0) {
      throw new IllegalArgumentException(
          "ledger.queue.retry-max-delay must be >= retry-base-delay");
    }
  }

  /** The defaults, for tests and tools. */
  public static QueueRetryProperties defaults() {
    return new QueueRetryProperties(
        false,
        5,
        false,
        3,
        Duration.ofMillis(100),
        Duration.ofSeconds(1),
        Duration.ofMinutes(5),
        Duration.ofMillis(200),
        Duration.ofSeconds(30));
  }
}
