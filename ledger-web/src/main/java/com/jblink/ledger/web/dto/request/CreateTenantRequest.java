package com.jblink.ledger.web.dto.request;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Null;
import jakarta.validation.constraints.Size;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * {@code POST /admin/tenants} (07 §1).
 *
 * @param masterKey the master-key secret to use; generated when absent
 *     <p>{@code webhook_url}, {@code webhook_secret} and {@code webhook_headers} belonged to
 *     webhooks, which are removed (jledger Q13, D-103.1). They are read only so that a request
 *     sending one is refused with 400 {@code GEN_VALIDATION_ERROR} as an unknown parameter (D-16)
 *     instead of being silently dropped, and are left out of the OpenAPI document.
 * @param timezone the tenant's IANA zone ID (jledger 09); {@code Asia/Dhaka} when absent
 */
public record CreateTenantRequest(
    @NotBlank @Size(max = 255) String name,
    @Nullable String masterKey,
    @Nullable Map<String, Object> settings,
    @Nullable String timezone,
    @Schema(hidden = true) @Null(message = WEBHOOKS_REMOVED) @Nullable Object webhookUrl,
    @Schema(hidden = true) @Null(message = WEBHOOKS_REMOVED) @Nullable Object webhookSecret,
    @Schema(hidden = true) @Null(message = WEBHOOKS_REMOVED) @Nullable Object webhookHeaders) {

  /** The 400 message for a removed webhook setting (D-16, D-103.1). */
  public static final String WEBHOOKS_REMOVED = "unknown parameter: webhooks were removed";

  @Override
  public String toString() {
    return "CreateTenantRequest[name=" + name + "]";
  }
}
