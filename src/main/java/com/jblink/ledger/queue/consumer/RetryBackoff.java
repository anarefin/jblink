package com.jblink.ledger.queue.consumer;

import java.time.Duration;
import java.util.function.LongUnaryOperator;

/**
 * Exponential backoff with jitter (04 §3.4: base 1 s, max 5 min): retry {@code n} (1-based) waits a
 * random time in {@code [d/2, d]} with {@code d = min(max, base * 2^(n-1))}, so retries of many
 * tasks that failed together spread out.
 */
public final class RetryBackoff {

  private final Duration base;
  private final Duration max;
  private final LongUnaryOperator random;

  /**
   * A backoff with its own randomness.
   *
   * @param random returns a value in {@code [0, bound)} for a positive bound
   */
  public RetryBackoff(Duration base, Duration max, LongUnaryOperator random) {
    if (base.isNegative() || base.isZero() || max.compareTo(base) < 0) {
      throw new IllegalArgumentException("backoff needs 0 < base <= max");
    }
    this.base = base;
    this.max = max;
    this.random = random;
  }

  public RetryBackoff(Duration base, Duration max) {
    this(base, max, bound -> java.util.concurrent.ThreadLocalRandom.current().nextLong(bound));
  }

  /** The wait before retry {@code retry} (1-based). */
  public Duration delay(int retry) {
    long maxMillis = max.toMillis();
    long d = base.toMillis();
    for (int i = 1; i < retry && d < maxMillis; i++) {
      d = d * 2;
    }
    d = Math.min(d, maxMillis);
    long half = d / 2;
    return Duration.ofMillis(half + (d - half > 0 ? random.applyAsLong(d - half + 1) : 0));
  }
}
