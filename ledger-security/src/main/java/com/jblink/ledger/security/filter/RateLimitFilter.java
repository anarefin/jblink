package com.jblink.ledger.security.filter;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.ErrorEnvelope;
import com.jblink.ledger.common.util.RedisKeys;
import com.jblink.ledger.security.config.RateLimitProperties;
import com.jblink.ledger.security.context.LedgerAuthentication;
import com.jblink.ledger.security.service.RateLimit;
import com.jblink.ledger.security.service.RequestRateLimiter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Duration;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.json.JsonMapper;

/**
 * Distributed per-caller rate limit (07 §3, §6). Runs after authentication, because the bucket is
 * the caller's: {@code ledger:ratelimit:principal:<spiffe id>} for an authenticated caller, and
 * {@code ledger:ratelimit:ip:<client ip>} for an anonymous request (only possible with {@code
 * ledger.security.secure=false}). The limit is {@code ledger.rate-limit.*}; with none configured no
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
  private final RateLimitProperties properties;
  private final JsonMapper json;

  public RateLimitFilter(
      RequestRateLimiter limiter, RateLimitProperties properties, JsonMapper json) {
    this.limiter = limiter;
    this.properties = properties;
    this.json = json;
  }

  @Override
  protected boolean shouldNotFilter(HttpServletRequest request) {
    return ClientCertIdentityFilter.isPublicPath(request);
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    Optional<RateLimit> limit = properties.global();
    if (limit.isPresent()) {
      String key =
          SecurityContextHolder.getContext().getAuthentication() instanceof LedgerAuthentication c
              ? RedisKeys.rateLimitPrincipal(c.getName())
              : RedisKeys.rateLimitIp(request.getRemoteAddr());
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
