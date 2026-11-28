package com.jblink.ledger.service.model;

/**
 * A new API key and its plaintext, which is returned only here (07 §4.3).
 *
 * @param key the plaintext to send as {@code X-Jblink-Key}
 */
public record CreatedApiKey(ApiKey apiKey, String key) {

  @Override
  public String toString() {
    return "CreatedApiKey[apiKey=" + apiKey + "]";
  }
}
