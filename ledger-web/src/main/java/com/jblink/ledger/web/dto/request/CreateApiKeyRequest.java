package com.jblink.ledger.web.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * {@code POST /api-keys} (05 §12). {@code owner} is checked by the owner rules rather than by bean
 * validation, so a master key that omits it gets {@code APIKEY_OWNER_REQUIRED} (07 §4.3).
 */
public record CreateApiKeyRequest(
    @NotBlank @Size(max = 255) String name,
    @NotEmpty List<@NotBlank String> scopes,
    @Nullable @Size(max = 255) String owner,
    @NotNull Instant expiresAt) {}
