package com.jblink.ledger.web.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * {@code POST /admin/tenants} (07 §1).
 *
 * @param masterKey the master-key secret to use; generated when absent
 * @param timezone the tenant's IANA zone ID (jledger 09); {@code Asia/Dhaka} when absent
 */
public record CreateTenantRequest(
    @NotBlank @Size(max = 255) String name,
    @Nullable String masterKey,
    @Nullable Map<String, Object> settings,
    @Nullable String timezone) {

  @Override
  public String toString() {
    return "CreateTenantRequest[name=" + name + "]";
  }
}
