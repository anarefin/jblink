package com.jblink.ledger.security.filter;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.security.config.ErrorEnvelopeWriter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import org.jspecify.annotations.Nullable;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Guards the Prometheus scrape ({@code /metrics}, {@code /actuator/prometheus}) with {@code
 * Authorization: Bearer <ledger.security.metrics-bearer-token>} (07 §7, API-7; port of Jblink
 * {@code MetricsAuth}).
 *
 * <ul>
 *   <li>Secure mode with no token configured: 403 {@code AUTH_METRICS_DISABLED}, whatever is sent.
 *   <li>Insecure (profile {@code local}) with no token configured: open.
 *   <li>A token configured: no header, or a scheme other than exactly {@code "Bearer "}, is 401
 *       {@code AUTH_METRICS_TOKEN_REQUIRED}; any other value than the exact token is 401 {@code
 *       AUTH_INVALID_BEARER_TOKEN}. No trimming, and never from the query string.
 * </ul>
 */
public final class MetricsBearerTokenFilter extends OncePerRequestFilter {

  static final String DISABLED =
      "Metrics endpoint unavailable: metrics_bearer_token must be configured when secure mode is"
          + " enabled";
  static final String REQUIRED = "Authorization required for metrics endpoint";
  static final String WRONG_SCHEME = "Authorization header must use Bearer scheme";
  static final String INVALID = "Invalid bearer token";

  private static final String PREFIX = "Bearer ";

  private final ErrorEnvelopeWriter errors;
  private final boolean secure;
  private final byte @Nullable [] tokenDigest;

  public MetricsBearerTokenFilter(
      ErrorEnvelopeWriter errors, boolean secure, @Nullable String token) {
    this.errors = errors;
    this.secure = secure;
    this.tokenDigest = token == null || token.isEmpty() ? null : sha256(token);
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    byte[] expected = tokenDigest;
    if (expected == null) {
      if (secure) {
        errors.reject(request, response, ErrorCode.AUTH_METRICS_DISABLED, DISABLED);
        return;
      }
      chain.doFilter(request, response);
      return;
    }
    String authorization = request.getHeader("Authorization");
    if (authorization == null || authorization.isEmpty()) {
      errors.reject(request, response, ErrorCode.AUTH_METRICS_TOKEN_REQUIRED, REQUIRED);
      return;
    }
    if (!authorization.startsWith(PREFIX)) {
      errors.reject(request, response, ErrorCode.AUTH_METRICS_TOKEN_REQUIRED, WRONG_SCHEME);
      return;
    }
    // Constant time, and independent of the configured token's length.
    if (!MessageDigest.isEqual(expected, sha256(authorization.substring(PREFIX.length())))) {
      errors.reject(request, response, ErrorCode.AUTH_INVALID_BEARER_TOKEN, INVALID);
      return;
    }
    chain.doFilter(request, response);
  }

  private static byte[] sha256(String value) {
    try {
      return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}
