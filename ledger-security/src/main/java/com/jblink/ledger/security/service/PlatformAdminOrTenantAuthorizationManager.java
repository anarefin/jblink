package com.jblink.ledger.security.service;

import com.jblink.ledger.security.context.LedgerAuthentication;
import java.util.function.Supplier;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.authorization.AuthorizationManager;
import org.springframework.security.authorization.AuthorizationResult;
import org.springframework.security.core.Authentication;
import org.springframework.security.web.access.intercept.RequestAuthorizationContext;

/**
 * For the tenant routes the platform admin may also call ({@code
 * TenantBindingFilter.PLATFORM_ADMIN_TENANT_PATHS}): the platform admin without a tenant is
 * granted; every tenant caller is decided by {@code tenant} as on any other route, so its refusal
 * keeps its 06 §3 code.
 */
public final class PlatformAdminOrTenantAuthorizationManager
    implements AuthorizationManager<RequestAuthorizationContext> {

  private final AuthorizationManager<RequestAuthorizationContext> tenant;

  public PlatformAdminOrTenantAuthorizationManager(
      AuthorizationManager<RequestAuthorizationContext> tenant) {
    this.tenant = tenant;
  }

  @Override
  public AuthorizationResult authorize(
      Supplier<? extends Authentication> authentication, RequestAuthorizationContext context) {
    if (authentication.get() instanceof LedgerAuthentication caller
        && caller.tenantId().isEmpty()
        && caller.getAuthorities().stream()
            .anyMatch(a -> LedgerAuthentication.ROLE_PLATFORM_ADMIN.equals(a.getAuthority()))) {
      return new AuthorizationDecision(true);
    }
    AuthorizationResult result = tenant.authorize(authentication, context);
    return result == null ? new AuthorizationDecision(false) : result;
  }
}
