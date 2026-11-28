package com.jblink.ledger.service.model;

import java.security.Principal;
import java.time.Instant;
import java.util.List;

/**
 * The tenant credential behind a request (07 §4.3): the tenant master key, which holds every scope,
 * or an API key with its owner and scopes. Never holds the credential itself.
 */
public sealed interface Caller extends Principal {

  /** The tenant master key (A-14). */
  record MasterKey() implements Caller {
    @Override
    public String getName() {
      return "master_key";
    }

    /** The log label (the MDC {@code principal}). */
    @Override
    public String toString() {
      return getName();
    }
  }

  /**
   * An API key.
   *
   * @param apiKeyId {@code api_key_<uuid>}
   * @param ownerId the key's {@code owner_id}
   * @param scopes {@code resource:action} scopes (07 §5)
   * @param expiresAt the key's own expiry; keys it creates may not outlive it
   */
  record ApiKey(String apiKeyId, String ownerId, List<String> scopes, Instant expiresAt)
      implements Caller {
    public ApiKey {
      scopes = List.copyOf(scopes);
    }

    @Override
    public String getName() {
      return apiKeyId;
    }

    /** The log label (the MDC {@code principal}): the key id, never the key. */
    @Override
    public String toString() {
      return getName();
    }
  }
}
