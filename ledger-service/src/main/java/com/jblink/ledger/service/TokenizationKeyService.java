package com.jblink.ledger.service;

/**
 * Per-tenant tokenization data keys (07 §8, 02 §2.1): a random 32-byte key per tenant, wrapped by
 * the configured {@link KeyProvider} and stored in {@code tenants.tokenization_key_ref}.
 */
public interface TokenizationKeyService {

  /**
   * The tenant's data key, created and stored on first use. The caller gets its own copy.
   *
   * @throws com.jblink.ledger.common.exception.ForbiddenException {@code IDT_TOKENIZATION_DISABLED}
   *     when no key provider is configured, or the stored key was wrapped by a provider or key that
   *     is not available
   */
  byte[] dataKey(String tenantId);
}
