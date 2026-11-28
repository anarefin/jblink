package com.jblink.ledger.service.model;

/**
 * A newly created tenant and its plaintext master key ({@code mk_<tenant_id>_<secret>}), which is
 * returned this once and never stored.
 */
public record CreatedTenant(Tenant tenant, String masterKey) {

  @Override
  public String toString() {
    return "CreatedTenant[tenantId=" + tenant.tenantId() + "]";
  }
}
