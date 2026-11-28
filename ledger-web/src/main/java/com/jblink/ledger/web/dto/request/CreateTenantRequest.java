package com.jblink.ledger.web.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * {@code POST /admin/tenants} (07 §1).
 *
 * @param masterKey the master-key secret to use; generated when absent
 */
public record CreateTenantRequest(
    @NotBlank @Size(max = 255) String name,
    @Nullable String masterKey,
    @Nullable String webhookUrl,
    @Nullable String webhookSecret,
    @Nullable Map<String, String> webhookHeaders,
    @Nullable Map<String, Object> settings) {

  @Override
  public String toString() {
    return "CreateTenantRequest[name=" + name + "]";
  }
}
