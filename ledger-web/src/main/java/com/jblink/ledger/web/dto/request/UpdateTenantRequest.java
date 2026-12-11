package com.jblink.ledger.web.dto.request;

import jakarta.validation.constraints.Pattern;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/** {@code PATCH /admin/tenants/{id}} (07 §1). Absent fields stay unchanged. */
public record UpdateTenantRequest(
    @Nullable @Pattern(regexp = "ACTIVE|SUSPENDED", message = "must be ACTIVE or SUSPENDED")
        String status,
    @Nullable Map<String, Object> settings) {

  @Override
  public String toString() {
    return "UpdateTenantRequest[status=" + status + "]";
  }
}
