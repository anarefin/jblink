package com.jblink.ledger.service.domain;

import java.util.Objects;

/**
 * A balance named within its tenant: the key of per-balance in-memory caches and meters that span
 * tenants (balance ids are unique per tenant, not across them).
 */
public record TenantBalanceKey(String tenantId, String balanceId) {

  public TenantBalanceKey {
    Objects.requireNonNull(tenantId, "tenantId");
    Objects.requireNonNull(balanceId, "balanceId");
  }
}
