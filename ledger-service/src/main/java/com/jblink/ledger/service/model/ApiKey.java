package com.jblink.ledger.service.model;

import java.time.Instant;
import java.util.List;
import org.jspecify.annotations.Nullable;

/** An API key without its plaintext (01 §3.8). */
public record ApiKey(
    String apiKeyId,
    String name,
    String ownerId,
    List<String> scopes,
    Instant expiresAt,
    Instant createdAt,
    @Nullable Instant lastUsedAt,
    boolean revoked,
    @Nullable Instant revokedAt) {

  public ApiKey {
    scopes = List.copyOf(scopes);
  }
}
