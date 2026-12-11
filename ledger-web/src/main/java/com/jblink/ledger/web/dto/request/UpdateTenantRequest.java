package com.jblink.ledger.web.dto.request;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Null;
import jakarta.validation.constraints.Pattern;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * {@code PATCH /admin/tenants/{id}} (07 §1). Absent fields stay unchanged.
 *
 * <p>{@code webhook_url}, {@code webhook_secret} and {@code webhook_headers} belonged to webhooks,
 * which are removed (jledger Q13, D-103.1). They are read only so that a request sending one is
 * refused with 400 {@code GEN_VALIDATION_ERROR} as an unknown parameter (D-16) instead of being
 * silently dropped, and are left out of the OpenAPI document.
 *
 * @param timezone a new IANA zone ID (jledger 09)
 */
public record UpdateTenantRequest(
    @Nullable @Pattern(regexp = "ACTIVE|SUSPENDED", message = "must be ACTIVE or SUSPENDED")
        String status,
    @Nullable Map<String, Object> settings,
    @Nullable String timezone,
    @Schema(hidden = true) @Null(message = CreateTenantRequest.WEBHOOKS_REMOVED)
        @Nullable Object webhookUrl,
    @Schema(hidden = true) @Null(message = CreateTenantRequest.WEBHOOKS_REMOVED)
        @Nullable Object webhookSecret,
    @Schema(hidden = true) @Null(message = CreateTenantRequest.WEBHOOKS_REMOVED)
        @Nullable Object webhookHeaders) {

  @Override
  public String toString() {
    return "UpdateTenantRequest[status=" + status + "]";
  }
}
