package com.jblink.ledger.web.controller;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.ForbiddenException;
import com.jblink.ledger.common.exception.ValidationException;
import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.service.SelfReconciliationService;
import com.jblink.ledger.service.TenantService;
import com.jblink.ledger.service.model.Caller;
import com.jblink.ledger.web.dto.response.SelfReconResponse;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * {@code POST /admin/self-recon/run[?tenant=<id>]} (jledger 12, D-112.1, D-112.2): runs the
 * self-reconciliation now and answers 200 with the result, clean or not.
 *
 * <ul>
 *   <li>The tenant admin (master key, or a {@code tenant_admin} token) runs its own tenant; {@code
 *       tenant}, if given, must be that tenant (403 otherwise). An API key gets 403 {@code
 *       AUTH_INSUFFICIENT_PERMISSIONS} whatever its scopes.
 *   <li>The platform admin names the tenant with {@code ?tenant=} (400 {@code GEN_VALIDATION_ERROR}
 *       without it, 404 {@code TENANT_NOT_FOUND} for an unknown one).
 * </ul>
 *
 * <p>The only {@code /admin/**} route a tenant credential reaches (SecurityConfiguration).
 */
@RestController
@RequestMapping("/admin/self-recon/run")
public class AdminSelfReconController {

  private final SelfReconciliationService selfRecon;
  private final TenantService tenants;

  public AdminSelfReconController(SelfReconciliationService selfRecon, TenantService tenants) {
    this.selfRecon = selfRecon;
    this.tenants = tenants;
  }

  @PostMapping
  public ResponseEntity<SelfReconResponse> run(
      @RequestParam(name = "tenant", required = false) @Nullable String tenant,
      @AuthenticationPrincipal(errorOnInvalidType = false) @Nullable Caller caller) {
    String requested = tenant == null || tenant.isBlank() ? null : tenant.trim();
    Optional<String> bound = TenantContext.current();
    if (bound.isPresent()) {
      ResourceScopes.requireAdmin(caller);
      if (requested != null && !requested.equals(bound.get())) {
        throw new ForbiddenException(
            ErrorCode.AUTH_INSUFFICIENT_PERMISSIONS,
            "a tenant credential may only reconcile its own tenant");
      }
      return ResponseEntity.ok(SelfReconResponse.of(selfRecon.run(null)));
    }
    if (requested == null) {
      throw new ValidationException(
          ErrorCode.GEN_VALIDATION_ERROR, "tenant is required for the platform admin");
    }
    String target = tenants.get(requested).tenantId();
    return ResponseEntity.ok(
        SelfReconResponse.of(TenantContext.callAs(target, () -> selfRecon.run(null))));
  }
}
