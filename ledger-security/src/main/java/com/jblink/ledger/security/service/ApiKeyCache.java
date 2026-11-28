package com.jblink.ledger.security.service;

import com.jblink.ledger.service.model.VerifiedApiKey;
import java.util.Optional;

/**
 * Verified API keys by prefix (07 §4.3), so a hit skips the database and bcrypt. A revoked key is
 * replaced by a tombstone rather than deleted, so a verification that raced the revocation cannot
 * put the key back.
 */
public interface ApiKeyCache {

  /** A cache entry. */
  sealed interface Entry {}

  /**
   * A verified key.
   *
   * @param keyDigest hex SHA-256 of the whole presented key, compared in constant time on a hit
   */
  record Verified(VerifiedApiKey key, String keyDigest) implements Entry {
    @Override
    public String toString() {
      return "Verified[apiKeyId=" + key.apiKeyId() + "]";
    }
  }

  /** The key behind this prefix was revoked. */
  record Revoked() implements Entry {}

  Optional<Entry> get(String prefix);

  /** Stores the entry unless one (for example a tombstone) is already there. */
  void putIfAbsent(String prefix, Verified entry);

  /** Replaces any entry with a tombstone. */
  void markRevoked(String prefix);

  /** No caching: every request verifies against the database. */
  static ApiKeyCache none() {
    return new ApiKeyCache() {
      @Override
      public Optional<Entry> get(String prefix) {
        return Optional.empty();
      }

      @Override
      public void putIfAbsent(String prefix, Verified entry) {}

      @Override
      public void markRevoked(String prefix) {}
    };
  }
}
