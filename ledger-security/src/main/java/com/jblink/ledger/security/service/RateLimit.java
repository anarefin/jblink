package com.jblink.ledger.security.service;

import java.util.Optional;
import org.jspecify.annotations.Nullable;

/**
 * A token bucket (07 §6): {@code burst} tokens, refilled at {@code rps} per second.
 *
 * <p>Jblink's rules: if only {@code burst} is set, rps = burst / 2; if only {@code rps} is set,
 * burst = 2 × rps; with neither, the limit is Jblink's effectively unlimited 5M rps / 10M burst,
 * which is represented as no limit at all (no bucket is consulted).
 */
public record RateLimit(double rps, long burst) {

  public RateLimit {
    if (!(rps > 0) || burst < 1) {
      throw new IllegalArgumentException("rate limit needs rps > 0 and burst >= 1");
    }
  }

  /** The limit from {@code rps} and {@code burst}; empty when neither is set (unlimited). */
  public static Optional<RateLimit> of(@Nullable Double rps, @Nullable Long burst) {
    if (rps == null) {
      return burst == null ? Optional.empty() : Optional.of(new RateLimit(burst / 2.0, burst));
    }
    if (burst == null) {
      return Optional.of(new RateLimit(rps, Math.max(1, (long) Math.ceil(rps * 2))));
    }
    return Optional.of(new RateLimit(rps, burst));
  }
}
