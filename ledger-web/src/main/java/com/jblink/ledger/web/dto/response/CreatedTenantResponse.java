package com.jblink.ledger.web.dto.response;

import java.time.Instant;

/**
 * {@code 201} from {@code POST /admin/tenants} (07 §1): the only response that ever carries the
 * plaintext master key.
 */
public record CreatedTenantResponse(
    String tenantId,
    String name,
    String status,
    String masterKey,
    Instant createdAt,
    String timezone) {

  @Override
  public String toString() {
    return "CreatedTenantResponse[tenantId=" + tenantId + "]";
  }
}
