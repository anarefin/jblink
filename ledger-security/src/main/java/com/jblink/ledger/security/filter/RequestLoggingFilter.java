package com.jblink.ledger.security.filter;

import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.security.context.LedgerAuthentication;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Puts the caller into the MDC for every log line of an authenticated request (09 §2): {@code
 * tenant_id} and {@code principal} (a label such as {@code master_key}, never the credential).
 * {@code request_id} comes from the web module's request-ID filter and {@code trace_id} / {@code
 * span_id} from Micrometer Tracing.
 *
 * <p>It also writes one access-log line per request on {@code ledger.access}: method, path, status
 * and duration. The query string is never logged, since it may carry tokens (port of Blnk {@code
 * logrusAccessLogger}); neither are headers or bodies.
 *
 * <p>Registered as a servlet filter ordered after Spring Security's, so it runs inside the security
 * chain, where the authentication and the tenant binding are in place.
 */
public final class RequestLoggingFilter extends OncePerRequestFilter {

  public static final String TENANT_ID = "tenant_id";
  public static final String PRINCIPAL = "principal";

  private static final Logger access = LoggerFactory.getLogger("ledger.access");

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
    Optional<String> tenant = TenantContext.current();
    if (authentication instanceof LedgerAuthentication caller) {
      MDC.put(PRINCIPAL, String.valueOf(caller.getPrincipal()));
      if (tenant.isEmpty()) {
        tenant = caller.tenantId();
      }
    }
    tenant.ifPresent(id -> MDC.put(TENANT_ID, id));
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
      MDC.remove(TENANT_ID);
      MDC.remove(PRINCIPAL);
    }
  }
}
