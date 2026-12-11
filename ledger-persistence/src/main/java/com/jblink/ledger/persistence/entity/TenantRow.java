package com.jblink.ledger.persistence.entity;

import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * A row of {@code ledger.tenants} (02 §2.1), read and written as {@code ledger_admin} only. Not a
 * JPA entity: the table sits outside the RLS-bound persistence unit.
 *
 * @param masterKeyHash bcrypt hash of the master-key secret
 * @param timezone the tenant's IANA zone ID (jledger 09), for its daily jobs
 */
public record TenantRow(
    String tenantId,
    String name,
    String status,
    @Nullable String masterKeyHash,
    Map<String, Object> settings,
    Instant createdAt,
    String timezone) {

  public TenantRow {
    settings = Collections.unmodifiableMap(new LinkedHashMap<>(settings));
  }

  @Override
  public String toString() {
    return "TenantRow[tenantId=" + tenantId + ", status=" + status + "]";
  }
}
