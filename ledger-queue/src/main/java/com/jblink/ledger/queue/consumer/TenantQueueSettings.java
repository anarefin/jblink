package com.jblink.ledger.queue.consumer;

import com.jblink.ledger.service.TenantService;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The per-tenant override of {@code ledger.queue.insufficient-fund-retries} (09 §1): {@code
 * tenants.settings.insufficient_fund_retries} (also read as {@code insufficient-fund-retries}),
 * cached per instance for a short while. A tenant without the key, or a failed lookup, uses the
 * global value.
 */
public class TenantQueueSettings {

  static final String KEY = "insufficient_fund_retries";
  static final String KEY_KEBAB = "insufficient-fund-retries";

  private static final Logger log = LoggerFactory.getLogger(TenantQueueSettings.class);

  private record Cached(boolean value, Instant until) {}

  private final TenantService tenants;
  private final boolean global;
  private final Duration ttl;
  private final Clock clock;
  private final Map<String, Cached> cache = new ConcurrentHashMap<>();

  public TenantQueueSettings(TenantService tenants, boolean global, Duration ttl, Clock clock) {
    this.tenants = tenants;
    this.global = global;
    this.ttl = ttl;
    this.clock = clock;
  }

  /** Whether {@code tenantId}'s insufficient-funds failures are retried. */
  public boolean insufficientFundRetries(String tenantId) {
    Instant now = clock.instant();
    Cached cached = cache.get(tenantId);
    if (cached != null && now.isBefore(cached.until())) {
      return cached.value();
    }
    boolean value;
    try {
      value = resolve(tenants.get(tenantId).settings(), global);
    } catch (RuntimeException e) {
      log.warn("tenant queue settings lookup failed: {}", e.getClass().getSimpleName());
      return global;
    }
    cache.put(tenantId, new Cached(value, now.plus(ttl)));
    return value;
  }

  /** The tenant's own setting if it has one, else {@code global}. */
  static boolean resolve(Map<String, Object> settings, boolean global) {
    Object own = settings.containsKey(KEY) ? settings.get(KEY) : settings.get(KEY_KEBAB);
    if (own instanceof Boolean b) {
      return b;
    }
    if (own instanceof String s && (s.equalsIgnoreCase("true") || s.equalsIgnoreCase("false"))) {
      return Boolean.parseBoolean(s);
    }
    return global;
  }
}
