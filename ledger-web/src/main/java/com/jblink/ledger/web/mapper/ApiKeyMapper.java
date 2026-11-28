package com.jblink.ledger.web.mapper;

import com.jblink.ledger.service.model.ApiKey;
import com.jblink.ledger.service.model.CreatedApiKey;
import com.jblink.ledger.service.model.NewApiKey;
import com.jblink.ledger.web.dto.request.CreateApiKeyRequest;
import com.jblink.ledger.web.dto.response.ApiKeyResponse;
import org.jspecify.annotations.Nullable;

/** API-key DTOs to and from service models (hand-written: flat records). */
public final class ApiKeyMapper {

  private ApiKeyMapper() {}

  public static NewApiKey toModel(CreateApiKeyRequest request) {
    return new NewApiKey(
        request.name().trim(), request.owner(), request.scopes(), request.expiresAt());
  }

  public static ApiKeyResponse toResponse(CreatedApiKey created) {
    return toResponse(created.apiKey(), created.key());
  }

  public static ApiKeyResponse toResponse(ApiKey key) {
    return toResponse(key, null);
  }

  private static ApiKeyResponse toResponse(ApiKey key, @Nullable String plaintext) {
    return new ApiKeyResponse(
        key.apiKeyId(),
        plaintext,
        key.name(),
        key.ownerId(),
        key.scopes(),
        key.expiresAt(),
        key.createdAt(),
        key.lastUsedAt(),
        key.revoked(),
        key.revokedAt());
  }
}
