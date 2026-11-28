package com.jblink.ledger.service.model;

import java.time.Instant;
import java.util.List;

/**
 * An API key whose plaintext matched its bcrypt hash, and which was neither revoked nor expired at
 * verification time.
 *
 * @param keyPrefix the first 16 characters of the key, its cache key
 */
public record VerifiedApiKey(
    String apiKeyId,
    String tenantId,
    String ownerId,
    List<String> scopes,
    Instant expiresAt,
    String keyPrefix) {

  public VerifiedApiKey {
    scopes = List.copyOf(scopes);
  }

  public Caller.ApiKey caller() {
    return new Caller.ApiKey(apiKeyId, ownerId, scopes, expiresAt);
  }
}
