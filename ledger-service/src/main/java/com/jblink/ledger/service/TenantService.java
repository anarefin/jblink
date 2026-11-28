package com.jblink.ledger.service;

import com.jblink.ledger.service.model.CreatedTenant;
import com.jblink.ledger.service.model.NewTenant;
import com.jblink.ledger.service.model.Tenant;
import com.jblink.ledger.service.model.TenantPatch;
import com.jblink.ledger.service.model.WebhookTarget;
import java.util.List;
import java.util.Optional;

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
  Optional<CreatedTenant> bootstrapDefaultTenant(String name, String masterKeySecret);

  /**
   * Where {@code tenantId}'s webhooks go (ticket 26), with its secret decrypted; empty when the
   * tenant is unknown or has no {@code webhook_url}.
   *
   * @throws IllegalStateException if a stored secret cannot be decrypted with the configured key
   */
  Optional<WebhookTarget> webhookTarget(String tenantId);

  /**
   * {@code tenantId}'s decrypted {@code webhook_secret}, which also signs its hook calls (ticket
   * 27, 07 §9), whether or not it has a {@code webhook_url}; empty when unknown or unset.
   *
   * @throws IllegalStateException if the stored secret cannot be decrypted with the configured key
   */
  Optional<String> signingSecret(String tenantId);
}
