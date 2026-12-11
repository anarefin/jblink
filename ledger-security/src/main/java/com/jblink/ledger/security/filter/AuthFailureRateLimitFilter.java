package com.jblink.ledger.security.filter;

import com.jblink.ledger.security.service.RateLimit;
import com.jblink.ledger.security.service.RequestRateLimiter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.time.Duration;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.json.JsonMapper;

/**
 * Pre-authentication limit on refused credentials per client address (07 §4.1, §6), against
 * credential brute force and bcrypt exhaustion. It runs ahead of the bearer-token and credential
 * filters: a client whose bucket ({@link #bucketKey}) is empty gets 429 {@code GEN_RATE_LIMITED}
 * with {@code Retry-After} before any credential is checked. Each request takes a token atomically
 * before the credential is checked and gets it back unless it is answered 401 (a credential
 * filter's refusal or an entry point), so concurrent requests cannot all pass on the last token and
 * successful requests are not counted. The per-caller limit after authentication ({@link
 * RateLimitFilter}) is unchanged.
 *
 * <p>The client is {@link HttpServletRequest#getRemoteAddr()}, an IPv6 address by its /64;
 * forwarded headers are not trusted, so clients sharing an address share its bucket. Public paths
 * and health probes are exempt. If Redis cannot answer, the request proceeds.
 */
public final class AuthFailureRateLimitFilter extends OncePerRequestFilter {

  static final String KEY_PREFIX = "ledger:ratelimit:authfail:";

  private static final Logger log = LoggerFactory.getLogger(AuthFailureRateLimitFilter.class);

  private final RequestRateLimiter limiter;
  private final RateLimit limit;
  private final JsonMapper json;
  private final Mode mode;

  /** How a request uses the bucket. */
  public enum Mode {
    /**
     * Every request takes a token before its credential is checked and gives it back unless it is
     * refused (401): concurrent bad requests can never pass on the last token, but more requests in
     * flight from one address than the burst are refused even when valid.
     */
    RESERVE,
    /**
     * Jledger 19 (D-119.1), gateway mode: a request only checks that a token is left, and takes one
     * only when it is refused for a wrong or missing gateway shared secret ({@link
     * GatewayAuthenticationFilter#SECRET_REFUSED_ATTRIBUTE}), i.e. when it did not come through the
     * gateway. Other refusals (a wrong platform key sent through the gateway) are not charged, so a
     * caller behind the gateway cannot lock the gateway's address out. Concurrent bad requests may
     * overshoot the limit by at most the number in flight before the first refusals are charged.
     */
    CHARGE_REFUSALS
  }

  public AuthFailureRateLimitFilter(RequestRateLimiter limiter, RateLimit limit, JsonMapper json) {
    this(limiter, limit, json, Mode.RESERVE);
  }

  public AuthFailureRateLimitFilter(
      RequestRateLimiter limiter, RateLimit limit, JsonMapper json, Mode mode) {
    this.limiter = limiter;
    this.limit = limit;
    this.json = json;
    this.mode = mode;
  }

  @Override
  protected boolean shouldNotFilter(HttpServletRequest request) {
    return CredentialAuthenticationFilter.isPublicPath(request);
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    String key = bucketKey(request.getRemoteAddr());
    if (mode == Mode.CHARGE_REFUSALS) {
      chargeRefusals(key, request, response, chain);
      return;
    }
    // Take the token before the credential is checked, so concurrent requests cannot all pass on
    // the last one; it is refunded below unless the request is answered 401.
    Optional<Duration> wait;
    try {
      wait = limiter.tryAcquire(key, limit);
    } catch (RuntimeException e) {
      log.warn(
          "auth failure limit check failed, request allowed: {}", e.getClass().getSimpleName());
      chain.doFilter(request, response);
      return;
    }
    if (wait.isPresent()) {
      RateLimitFilter.reject(json, response, wait.get());
      return;
    }
    boolean refused = false;
    try {
      chain.doFilter(request, response);
      refused = response.getStatus() == HttpServletResponse.SC_UNAUTHORIZED;
    } finally {
      if (!refused) {
        refund(key);
      }
    }
  }

  /**
   * {@code ledger:ratelimit:authfail:<client>}: an IPv4 address as is (an IPv4-mapped IPv6 address
   * is keyed as its IPv4 address), an IPv6 address by its /64 prefix in RFC 5952 form (e.g. {@code
   * 2001:db8:1:2::/64}), so a client rotating through its /64 shares one bucket. A remote address
   * that is not an IP literal is used verbatim; it is never resolved.
   */
  static String bucketKey(String remoteAddr) {
    InetAddress address;
    try {
      address = InetAddress.ofLiteral(remoteAddr);
    } catch (IllegalArgumentException e) {
      return KEY_PREFIX + remoteAddr;
    }
    if (address instanceof Inet6Address) {
      return KEY_PREFIX + slash64(address.getAddress());
    }
    return KEY_PREFIX + address.getHostAddress();
  }

  /** The first four groups, the longest run (of two or more) of zero groups shortened to ::. */
  private static String slash64(byte[] bytes) {
    int[] groups = new int[8];
    for (int i = 0; i < 4; i++) {
      groups[i] = ((bytes[2 * i] & 0xff) << 8) | (bytes[2 * i + 1] & 0xff);
    }
    int runStart = -1;
    int runLength = 0;
    for (int i = 0; i < groups.length; ) {
      if (groups[i] != 0) {
        i++;
        continue;
      }
      int start = i;
      while (i < groups.length && groups[i] == 0) {
        i++;
      }
      if (i - start > runLength) {
        runStart = start;
        runLength = i - start;
      }
    }
    StringBuilder out = new StringBuilder();
    for (int i = 0; i < groups.length; i++) {
      if (i == runStart) {
        out.append("::");
        i += runLength - 1;
        continue;
      }
      if (out.length() > 0 && out.charAt(out.length() - 1) != ':') {
        out.append(':');
      }
      out.append(Integer.toHexString(groups[i]));
    }
    return out.append("/64").toString();
  }

  private void chargeRefusals(
      String key, HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    Optional<Duration> wait;
    try {
      wait = limiter.peek(key, limit);
    } catch (RuntimeException e) {
      log.warn(
          "auth failure limit check failed, request allowed: {}", e.getClass().getSimpleName());
      chain.doFilter(request, response);
      return;
    }
    if (wait.isPresent()) {
      RateLimitFilter.reject(json, response, wait.get());
      return;
    }
    chain.doFilter(request, response);
    if (response.getStatus() == HttpServletResponse.SC_UNAUTHORIZED
        && Boolean.TRUE.equals(
            request.getAttribute(GatewayAuthenticationFilter.SECRET_REFUSED_ATTRIBUTE))) {
      try {
        limiter.tryAcquire(key, limit);
      } catch (RuntimeException e) {
        log.warn("auth failure not charged: {}", e.getClass().getSimpleName());
      }
    }
  }

  private void refund(String key) {
    try {
      limiter.refund(key, limit);
    } catch (RuntimeException e) {
      log.warn("auth failure reservation not refunded: {}", e.getClass().getSimpleName());
    }
  }
}
