package com.jblink.ledger.service.model;

import java.time.Instant;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * {@code POST /api-keys} (05 §12).
 *
 * @param owner the owner to create the key for; the master key must name one, an API key defaults
 *     to its own
 */
public record NewApiKey(
    String name, @Nullable String owner, List<String> scopes, Instant expiresAt) {

  public NewApiKey {
    scopes = List.copyOf(scopes);
  }
}
