package com.jblink.ledger.service;

import com.jblink.ledger.service.model.CreatedTenant;
import com.jblink.ledger.service.model.NewTenant;
import com.jblink.ledger.service.model.Tenant;
import com.jblink.ledger.service.model.TenantPatch;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;

/**
 * Tenant management (07 §1) and master-key authentication (A-14, D-8). Runs as the {@code
 * ledger_admin} database role: {@code tenants} is not under RLS and no other role can reach it.
 */
public interface TenantService {

  /**
   * Creates the tenant and, in the same transaction, its general ledger (02 §4). Only the bcrypt
   * hash of the master-key secret is stored.
   */
  CreatedTenant create(NewTenant tenant);

  /** Newest first. */
  List<Tenant> list(int limit, int offset);

  /** Up to {@code limit} tenants with an id above {@code afterTenantId} (all when null), by id. */
  List<Tenant> listAfter(@Nullable String afterTenantId, int limit);

  /** The page size of {@link #forEachTenant}. */
  int TENANT_PAGE = 100;

  /**
   * Runs {@code action} for every tenant, by id, a page of {@value #TENANT_PAGE} at a time. Pages
   * are keyed by tenant id, not offset, so a tenant created mid-scan never shifts another out of a
   * page: none already seen is visited twice and none already there is skipped. The background
   * jobs' one tenant loop; {@code action} handles its own failures.
   */
  default void forEachTenant(Consumer<Tenant> action) {
    String after = null;
    while (true) {
      List<Tenant> page = listAfter(after, TENANT_PAGE);
      for (Tenant tenant : page) {
        action.accept(tenant);
      }
      if (page.size() < TENANT_PAGE) {
        return;
      }
      after = page.getLast().tenantId();
    }
  }

  /**
   * One tenant.
   *
   * @throws com.jblink.ledger.common.exception.NotFoundException {@code TENANT_NOT_FOUND}
   */
  Tenant get(String tenantId);

  /**
   * Applies a partial update.
   *
   * @throws com.jblink.ledger.common.exception.NotFoundException {@code TENANT_NOT_FOUND}
   */
  Tenant update(String tenantId, TenantPatch patch);

  /**
   * Replaces the master key; the old one stops authenticating at once.
   *
   * @return the new key, {@code mk_<tenant_id>_<secret>}
   */
  String rotateMasterKey(String tenantId);

  /**
   * Verifies a master key and returns its tenant id.
   *
   * @throws com.jblink.ledger.common.exception.UnauthorizedException {@code AUTH_INVALID_API_KEY}
   *     when the key is malformed, names an unknown tenant or has a wrong secret
   * @throws com.jblink.ledger.common.exception.ForbiddenException {@code TENANT_SUSPENDED}
   */
  String authenticateMasterKey(String masterKey);

  /**
   * Creates the default tenant with {@code masterKeySecret} if no tenant exists yet (09 §1.1). Safe
   * to call from several instances at once.
   */
  Optional<CreatedTenant> bootstrapDefaultTenant(
      String name, String timezone, String masterKeySecret);

  /** {@link #bootstrapDefaultTenant(String, String, String)} in {@code Asia/Dhaka}. */
  default Optional<CreatedTenant> bootstrapDefaultTenant(String name, String masterKeySecret) {
    return bootstrapDefaultTenant(
        name, com.jblink.ledger.service.domain.TenantTimezone.DEFAULT, masterKeySecret);
  }
}
