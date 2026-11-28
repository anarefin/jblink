package com.jblink.ledger.service.model;

/**
 * Published inside the revoking transaction, so the authentication cache can drop the key once it
 * commits (07 §4.3).
 *
 * @param keyPrefix the revoked key's 16-character prefix
 */
public record ApiKeyRevoked(String keyPrefix) {}
