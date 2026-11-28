package com.jblink.ledger.security.filter;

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
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.json.JsonMapper;

/**
 * Pre-authentication limit on refused credentials per client address (07 §4.1, §6), against
 * credential brute force and bcrypt exhaustion. It runs ahead of the bearer-token and credential
 * filters: an address whose bucket {@code ledger:ratelimit:authfail:<remote addr>} is empty gets
 * 429 {@code GEN_RATE_LIMITED} with {@code Retry-After} before any credential is checked, and each
 * request answered 401 (a credential filter's refusal or an entry point) takes one token.
 * Successful requests are not counted; the per-caller limit after authentication ({@link
 * RateLimitFilter}) is unchanged.
 *
 * <p>The address is {@link HttpServletRequest#getRemoteAddr()}; forwarded headers are not trusted.
 * Public paths and health probes are exempt. If Redis cannot answer, the request proceeds.
 */
public final class AuthFailureRateLimitFilter extends OncePerRequestFilter {

  static final String KEY_PREFIX = "ledger:ratelimit:authfail:";

  private static final Logger log = LoggerFactory.getLogger(AuthFailureRateLimitFilter.class);

  private final RequestRateLimiter limiter;
  private final RateLimit limit;
  private final JsonMapper json;

  public AuthFailureRateLimitFilter(RequestRateLimiter limiter, RateLimit limit, JsonMapper json) {
    this.limiter = limiter;
    this.limit = limit;
    this.json = json;
  }

  @Override
  protected boolean shouldNotFilter(HttpServletRequest request) {
    return CredentialAuthenticationFilter.isPublicPath(request);
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    String key = KEY_PREFIX + request.getRemoteAddr();
    Optional<Duration> wait = peek(key);
    if (wait.isPresent()) {
      RateLimitFilter.reject(json, response, wait.get());
      return;
    }
    chain.doFilter(request, response);
    if (response.getStatus() == HttpServletResponse.SC_UNAUTHORIZED) {
      record(key);
    }
  }

  private Optional<Duration> peek(String key) {
    try {
      return limiter.peek(key, limit);
    } catch (RuntimeException e) {
      log.warn(
          "auth failure limit check failed, request allowed: {}", e.getClass().getSimpleName());
      return Optional.empty();
    }
  }

  private void record(String key) {
    try {
      limiter.tryAcquire(key, limit);
    } catch (RuntimeException e) {
      log.warn("auth failure not recorded: {}", e.getClass().getSimpleName());
    }
  }
}
