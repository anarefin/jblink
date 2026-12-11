package com.jblink.ledger.web.dto.response;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.Instant;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * An API key (01 §3.8). {@code key}, the plaintext, is present only in the creation response;
 * {@code revoked_at} only once revoked (Jblink {@code omitempty}).
 */
public record ApiKeyResponse(
    String apiKeyId,
    @JsonInclude(JsonInclude.Include.NON_NULL) @Nullable String key,
    String name,
    String ownerId,
    List<String> scopes,
    Instant expiresAt,
    Instant createdAt,
    @JsonInclude(JsonInclude.Include.NON_NULL) @Nullable Instant lastUsedAt,
    @JsonProperty("is_revoked") boolean revoked,
    @JsonInclude(JsonInclude.Include.NON_NULL) @Nullable Instant revokedAt) {

  @Override
  public String toString() {
    return "ApiKeyResponse[apiKeyId=" + apiKeyId + "]";
  }
}
