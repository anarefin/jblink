package com.jblink.ledger.security.service;

import java.util.Map;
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

  /** The {@code tenants.settings} key holding {@code {"rps": .., "burst": ..}} (09 §1). */
  public static final String TENANT_SETTING = "rate_limit";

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

  /** The tenant's own {@value #TENANT_SETTING} when it sets one, else {@code global}. */
  public static Optional<RateLimit> forTenant(
      Map<String, Object> settings, @Nullable RateLimit global) {
    if (settings.get(TENANT_SETTING) instanceof Map<?, ?> own) {
      Double rps = number(own.get("rps"));
      Double burst = number(own.get("burst"));
      Optional<RateLimit> limit = of(rps, burst == null ? null : (long) Math.floor(burst));
      if (limit.isPresent()) {
        return limit;
      }
    }
    return Optional.ofNullable(global);
  }

  private static @Nullable Double number(@Nullable Object value) {
    if (value instanceof Number n) {
      return n.doubleValue();
    }
    if (value instanceof String s && !s.isBlank()) {
      try {
        return Double.parseDouble(s.trim());
      } catch (NumberFormatException e) {
        return null;
      }
    }
    return null;
  }
}
