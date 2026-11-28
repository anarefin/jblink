package com.jblink.ledger.web.dto.request;

import jakarta.validation.constraints.Pattern;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * {@code PATCH /admin/tenants/{id}} (07 §1). Absent fields stay unchanged; an empty {@code
 * webhook_url} or {@code webhook_secret} clears it.
 */
public record UpdateTenantRequest(
    @Nullable @Pattern(regexp = "ACTIVE|SUSPENDED", message = "must be ACTIVE or SUSPENDED")
        String status,
    @Nullable String webhookUrl,
    @Nullable String webhookSecret,
    @Nullable Map<String, String> webhookHeaders,
    @Nullable Map<String, Object> settings) {

  @Override
  public String toString() {
    return "UpdateTenantRequest[status=" + status + "]";
  }
}
