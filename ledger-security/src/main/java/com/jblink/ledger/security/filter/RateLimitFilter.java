package com.jblink.ledger.security.filter;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.ErrorEnvelope;
import com.jblink.ledger.common.exception.NotFoundException;
import com.jblink.ledger.common.util.RedisKeys;
import com.jblink.ledger.security.config.RateLimitProperties;
import com.jblink.ledger.security.context.LedgerAuthentication;
import com.jblink.ledger.security.service.RateLimit;
import com.jblink.ledger.security.service.RequestRateLimiter;
import com.jblink.ledger.service.TenantService;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.json.JsonMapper;

/**
 * Distributed per-caller rate limit (07 §3, §6). Runs after authentication, because the bucket is
 * the caller's: {@code ledger:<tenant>:ratelimit:<credential>} (the API key id, {@code master_key}
 * or the JWT subject, ruling 9), {@code ledger:ratelimit:principal:<name>} for the platform admin,
 * and {@code ledger:ratelimit:ip:<client ip>} for unauthenticated requests. A tenant's {@code
 * settings.rate_limit} wins over {@code ledger.rate-limit.*} (09 §1). With no limit configured no
 * bucket is consulted (Jblink's effectively unlimited default).
 *
 * <p>Over the limit: 429 {@code GEN_RATE_LIMITED} in the standard envelope, with {@code
 * Retry-After} in whole seconds. Health probes are never limited. If Redis cannot answer, the
 * request proceeds (availability over strictness) and a warning is logged.
 */
public final class RateLimitFilter extends OncePerRequestFilter {

  static final String RATE_LIMITED = "rate limit exceeded";

  private static final Logger log = LoggerFactory.getLogger(RateLimitFilter.class);

  private final RequestRateLimiter limiter;
  private final TenantService tenants;
  private final RateLimitProperties properties;
  private final JsonMapper json;
  private final Clock clock;
  private final Map<String, CachedLimit> tenantLimits = new ConcurrentHashMap<>();

  public RateLimitFilter(
      RequestRateLimiter limiter,
      TenantService tenants,
      RateLimitProperties properties,
      JsonMapper json,
      Clock clock) {
    this.limiter = limiter;
    this.tenants = tenants;
    this.properties = properties;
    this.json = json;
    this.clock = clock;
  }

  private record CachedLimit(Optional<RateLimit> limit, Instant until) {}

  @Override
  protected boolean shouldNotFilter(HttpServletRequest request) {
    return CredentialAuthenticationFilter.isPublicPath(request);
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    Authentication auth = SecurityContextHolder.getContext().getAuthentication();
    String key;
    Optional<RateLimit> limit;
    if (auth instanceof LedgerAuthentication caller) {
      Optional<String> tenant = caller.tenantId();
      if (tenant.isPresent()) {
        key = RedisKeys.rateLimit(tenant.get(), caller.getName());
        limit = tenantLimit(tenant.get());
      } else {
        key = RedisKeys.Global.rateLimitPrincipal(caller.getName());
        limit = properties.global();
      }
    } else {
      key = RedisKeys.Global.rateLimitIp(request.getRemoteAddr());
      limit = properties.global();
    }
    if (limit.isPresent()) {
      Optional<Duration> wait = acquire(key, limit.get());
      if (wait.isPresent()) {
        reject(json, response, wait.get());
        return;
      }
    }
    chain.doFilter(request, response);
  }

  private Optional<Duration> acquire(String key, RateLimit limit) {
    try {
      return limiter.tryAcquire(key, limit);
    } catch (RuntimeException e) {
      log.warn("rate limit check failed, request allowed: {}", e.getClass().getSimpleName());
      return Optional.empty();
    }
  }

  /** The tenant's own limit or the global one, cached per instance for a short while. */
  private Optional<RateLimit> tenantLimit(String tenantId) {
    Instant now = clock.instant();
    CachedLimit cached = tenantLimits.get(tenantId);
    if (cached != null && now.isBefore(cached.until())) {
      return cached.limit();
    }
    @Nullable RateLimit global = properties.global().orElse(null);
    Optional<RateLimit> limit;
    try {
      limit = RateLimit.forTenant(tenants.get(tenantId).settings(), global);
    } catch (NotFoundException e) {
      limit = Optional.ofNullable(global);
    } catch (RuntimeException e) {
      log.warn("tenant rate limit lookup failed: {}", e.getClass().getSimpleName());
      return Optional.ofNullable(global);
    }
    tenantLimits.put(tenantId, new CachedLimit(limit, now.plus(properties.tenantSettingsTtl())));
    return limit;
  }

  /** 429 {@code GEN_RATE_LIMITED} in the standard envelope, {@code Retry-After} in seconds. */
  static void reject(JsonMapper json, HttpServletResponse response, Duration wait)
      throws IOException {
    long seconds = Math.max(1, (wait.toNanos() + 999_999_999L) / 1_000_000_000L);
    ErrorCode code = ErrorCode.GEN_RATE_LIMITED;
    response.setStatus(code.status());
    response.setHeader(HttpHeaders.RETRY_AFTER, Long.toString(seconds));
    response.setContentType(MediaType.APPLICATION_JSON_VALUE);
    json.writeValue(response.getOutputStream(), ErrorEnvelope.standard(code, RATE_LIMITED, null));
  }
}
