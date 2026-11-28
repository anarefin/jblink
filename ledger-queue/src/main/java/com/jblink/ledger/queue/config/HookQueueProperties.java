package com.jblink.ledger.queue.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Hook settings under {@code ledger.hooks.*} (08 §2; ticket 27).
 *
 * @param concurrency consumers of {@code ledger:q:hook} per worker instance
 * @param backoffBase the delay before the first retry of a failed call; it doubles per retry
 * @param backoffMax the longest delay between two attempts
 * @param visibilityTimeout how long a delivered, unacknowledged call stays with its consumer before
 *     another may claim it; above the 60 s maximum hook timeout, so a call never outlives it
 * @param preBlocking reserved for synchronous pre-transaction hooks (D-12); only {@code false}, the
 *     Jblink behaviour, is supported
 */
@ConfigurationProperties("ledger.hooks")
public record HookQueueProperties(
    @DefaultValue("10") int concurrency,
    @DefaultValue("1s") Duration backoffBase,
    @DefaultValue("1m") Duration backoffMax,
    @DefaultValue("90s") Duration visibilityTimeout,
    @DefaultValue("false") boolean preBlocking) {

  public HookQueueProperties {
    if (concurrency < 1
        || backoffBase.isNegative()
        || backoffBase.isZero()
        || backoffMax.compareTo(backoffBase) < 0
        || visibilityTimeout.compareTo(Duration.ofSeconds(2)) < 0) {
      throw new IllegalArgumentException(
          "ledger.hooks: concurrency must be >= 1, backoff-base positive and backoff-max >="
              + " backoff-base, visibility-timeout >= 2s");
    }
    if (preBlocking) {
      throw new IllegalArgumentException(
          "ledger.hooks.pre-blocking=true is not supported yet: pre-transaction hooks never block"
              + " (D-12)");
    }
  }

  /** The delay after failed attempt {@code n} (1-based): base × 2^(n-1), capped at the max. */
  public Duration backoff(int failedAttempt) {
    int shift = Math.min(Math.max(failedAttempt - 1, 0), 30);
    Duration delay = backoffBase.multipliedBy(1L << shift);
    return delay.compareTo(backoffMax) > 0 ? backoffMax : delay;
  }
}
