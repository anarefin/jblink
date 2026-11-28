package com.jblink.ledger.service.model;

/** {@code tenants.status} (02 §2.1). A suspended tenant's calls are refused (07 §1). */
public enum TenantStatus {
  ACTIVE,
  SUSPENDED
}
