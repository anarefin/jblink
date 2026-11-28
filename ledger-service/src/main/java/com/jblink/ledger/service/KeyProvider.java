package com.jblink.ledger.service;

/**
 * The master key-encryption key behind PII tokenization (07 §8): it wraps each tenant's 32-byte
 * data key (envelope encryption), and the wrapped form is stored in {@code
 * tenants.tokenization_key_ref} as {@code <name>:<wrapped>}. Implementations: {@code local} (a
 * 32-byte secret from {@code ledger.tokenization.local-secret}) and {@code aws-kms}. The tenant id
 * is bound to every wrap (associated data, or the KMS encryption context), so a wrapped key of one
 * tenant never unwraps for another.
 */
public interface KeyProvider {

  /** The provider's name, also the prefix of the references it writes. */
  String name();

  /** Wraps {@code dataKey} for {@code tenantId}; the result never contains the key. */
  String wrap(byte[] dataKey, String tenantId);

  /**
   * Unwraps a value made by {@link #wrap} for the same tenant.
   *
   * @throws KeyUnavailableException if it was wrapped by another key or for another tenant, or the
   *     key service cannot be reached
   */
  byte[] unwrap(String wrapped, String tenantId);

  /** The key cannot be wrapped or unwrapped; the message never carries key material. */
  final class KeyUnavailableException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public KeyUnavailableException(String message, Throwable cause) {
      super(message, cause);
    }
  }
}
