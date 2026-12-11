package com.jblink.ledger.security.filter;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.tenant.ActorContext;
import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.security.config.ErrorEnvelopeWriter;
import com.jblink.ledger.security.context.LedgerAuthentication;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import java.util.Optional;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Binds the authenticated tenant into {@link TenantContext} once per request, around the rest of
 * the chain and the controller (07 §2). An authenticated caller with no tenant (the platform admin)
 * outside {@code /admin/**} and {@link #PLATFORM_ADMIN_TENANT_PATHS} gets 401 {@code
 * AUTH_MISSING_PRINCIPAL} (07 §1).
 */
public final class TenantBindingFilter extends OncePerRequestFilter {

  /**
   * Tenant routes the platform admin may call too, without a tenant: the handler then acts for
   * every tenant (ticket 34: the all-tenants reindex). Exact paths; append, never restructure
   * (tickets 32, 39). {@code SecurityConfiguration} grants them to the platform admin.
   */
  public static final List<String> PLATFORM_ADMIN_TENANT_PATHS = List.of("/search/reindex");

  static final String MISSING_PRINCIPAL = "no tenant could be resolved for this request";

  private final ErrorEnvelopeWriter errors;

  public TenantBindingFilter(ErrorEnvelopeWriter errors) {
    this.errors = errors;
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
    if (!(authentication instanceof LedgerAuthentication caller)) {
      chain.doFilter(request, response);
      return;
    }
    Optional<String> tenant = caller.tenantId();
    if (tenant.isEmpty()) {
      if (isAdminPath(request)) {
        chain.doFilter(request, response);
      } else {
        errors.reject(request, response, ErrorCode.AUTH_MISSING_PRINCIPAL, MISSING_PRINCIPAL);
      }
      return;
    }
    try {
      TenantContext.callAs(
          tenant.get(),
          () ->
              ActorContext.callAs(
                  caller.getName(),
                  () -> {
                    chain.doFilter(request, response);
                    return null;
                  }));
    } catch (IOException | ServletException | RuntimeException | Error e) {
      throw e;
    } catch (Throwable e) {
      throw new ServletException(e);
    }
  }

  static boolean isAdminPath(HttpServletRequest request) {
    String path = request.getRequestURI().substring(request.getContextPath().length());
    return path.equals("/admin")
        || path.startsWith("/admin/")
        || PLATFORM_ADMIN_TENANT_PATHS.contains(path)
        || BACKUP_PATHS.contains(path);
  }

  /** The platform-admin backup endpoints outside {@code /admin} (08 §9, Jblink parity). */
  public static final java.util.Set<String> BACKUP_PATHS =
      java.util.Set.of("/backup", "/backup-s3");
}
