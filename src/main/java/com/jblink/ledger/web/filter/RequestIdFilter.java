package com.jblink.ledger.web.filter;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.slf4j.MDC;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * API-9: every response carries {@code X-Request-Id}, echoed from the request or generated. The
 * value is in the MDC under {@code request_id} for the whole request (09 §4), and in the request
 * attribute {@link #ATTRIBUTE}.
 *
 * <p>An incoming value is echoed only when it is a plain token (letters, digits, {@code . _ : -},
 * at most 128 characters), so a client cannot inject log lines or headers through it; anything else
 * is replaced by a generated ID.
 */
public class RequestIdFilter extends OncePerRequestFilter {

  public static final String HEADER = "X-Request-Id";
  public static final String MDC_KEY = "request_id";
  public static final String ATTRIBUTE = RequestIdFilter.class.getName() + ".requestId";

  private static final Pattern ACCEPTED = Pattern.compile("[A-Za-z0-9._:-]{1,128}");

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    String requestId = resolve(request.getHeader(HEADER));
    request.setAttribute(ATTRIBUTE, requestId);
    response.setHeader(HEADER, requestId);
    try (MDC.MDCCloseable ignored = MDC.putCloseable(MDC_KEY, requestId)) {
      chain.doFilter(request, response);
    }
  }

  /** The request ID of the current request, or {@code null} outside this filter. */
  public static @Nullable String requestId(ServletRequest request) {
    return request.getAttribute(ATTRIBUTE) instanceof String id ? id : null;
  }

  private static String resolve(@Nullable String incoming) {
    if (incoming != null && ACCEPTED.matcher(incoming).matches()) {
      return incoming;
    }
    return UUID.randomUUID().toString();
  }
}
