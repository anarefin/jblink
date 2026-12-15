package com.jblink.ledger.security.filter;

import com.jblink.ledger.security.context.LedgerAuthentication;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Puts the caller into the MDC for every log line of an authenticated request (09 §2): {@code
 * caller}, the SPIFFE ID of its mTLS client certificate (ADR 0005). {@code request_id} comes from
 * the web module's request-ID filter and {@code trace_id} / {@code span_id} from Micrometer
 * Tracing.
 *
 * <p>It also writes one access-log line per request on {@code ledger.access}: method, path, status
 * and duration. The query string is never logged, since it may carry tokens (port of Jblink {@code
 * logrusAccessLogger}); neither are headers or bodies.
 *
 * <p>Registered as a servlet filter ordered after Spring Security's, so it runs inside the security
 * chain, where the authentication and the actor binding are in place.
 */
public final class RequestLoggingFilter extends OncePerRequestFilter {

  public static final String CALLER = "caller";

  private static final Logger access = LoggerFactory.getLogger("ledger.access");

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
    if (authentication instanceof LedgerAuthentication caller) {
      MDC.put(CALLER, caller.getName());
    }
    long started = System.nanoTime();
    try {
      chain.doFilter(request, response);
    } finally {
      access
          .atInfo()
          .setMessage("{} {} {} {}ms")
          .addArgument(request.getMethod())
          .addArgument(request.getRequestURI())
          .addArgument(response.getStatus())
          .addArgument((System.nanoTime() - started) / 1_000_000)
          .log();
      MDC.remove(CALLER);
    }
  }
}
