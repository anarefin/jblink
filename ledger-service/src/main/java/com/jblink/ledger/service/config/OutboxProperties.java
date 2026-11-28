package com.jblink.ledger.service.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code ledger.outbox.*} (09 §1.1, 04 §8).
 *
 * @param pollInterval how often the relay claims due events
 * @param batchSize events claimed per poll
 * @param lease how long a claim holds an event before another relay may take it
 * @param maxAttempts failed attempts before an event becomes {@code failed}
 * @param retention how long {@code completed} events are kept
 * @param purgeInterval how often completed events past {@code retention} are deleted
 * @param backoffBase the delay after the first failed attempt, doubled per attempt
 * @param backoffMax the longest delay between attempts
 * @param fastPathConcurrency after-commit deliveries running at once; beyond it the relay delivers
 * @param relayEnabled whether this instance polls (the {@code api} role, 09 §5)
 * @param maxDeferral how long after it was written an event may keep being deferred ({@code
 *     OutboxDeferral}, which spends no attempt); past it the event is parked as {@code failed}
 */
@ConfigurationProperties("ledger.outbox")
public record OutboxProperties(
    @DefaultValue("1s") Duration pollInterval,
    @DefaultValue("100") int batchSize,
    @DefaultValue("30s") Duration lease,
    @DefaultValue("5") int maxAttempts,
    @DefaultValue("7d") Duration retention,
    @DefaultValue("1h") Duration purgeInterval,
    @DefaultValue("1s") Duration backoffBase,
    @DefaultValue("5m") Duration backoffMax,
    @DefaultValue("64") int fastPathConcurrency,
    @DefaultValue("true") boolean relayEnabled,
    @DefaultValue("1h") Duration maxDeferral) {

  public OutboxProperties {
    if (!positive(pollInterval)
        || batchSize < 1
        || !positive(lease)
        || maxAttempts < 1
        || !positive(retention)
        || !positive(purgeInterval)
        || !positive(backoffBase)
        || backoffMax.compareTo(backoffBase) < 0
        || fastPathConcurrency < 0
        || !positive(maxDeferral)) {
      throw new IllegalArgumentException(
          "ledger.outbox: durations must be positive, batch-size and max-attempts >= 1,"
              + " backoff-max >= backoff-base and fast-path-concurrency >= 0");
    }
  }

  /** The delay before retrying after failed attempt number {@code attempt} (1-based). */
  public Duration backoff(int attempt) {
    int shift = Math.min(Math.max(attempt - 1, 0), 30);
    Duration delay = backoffBase.multipliedBy(1L << shift);
    return delay.compareTo(backoffMax) > 0 ? backoffMax : delay;
  }

  private static boolean positive(Duration d) {
    return !d.isNegative() && !d.isZero();
  }
}
