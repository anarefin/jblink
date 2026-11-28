package com.jblink.ledger.service.impl;

import com.jblink.ledger.service.KeyProvider;
import com.jblink.ledger.service.domain.AtRestCipher;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.Random;

/**
 * The {@code local} key provider (07 §8, 09 §1.1): the master key is the 32-byte {@code
 * ledger.tokenization.local-secret} ({@code JBLINK_TOKENIZATION_SECRET}), given as 32 raw
 * characters as Jblink takes it, or as base64 of 32 bytes. Data keys are sealed with AES-256-GCM
 * and the tenant id as associated data ({@link AtRestCipher}).
 */
public final class LocalKeyProvider implements KeyProvider {

  public static final String NAME = "local";
  private static final int KEY_BYTES = 32;

  private final AtRestCipher cipher;

  private LocalKeyProvider(AtRestCipher cipher) {
    this.cipher = cipher;
  }

  /**
   * A provider for the configured secret.
   *
   * @throws IllegalArgumentException if the secret is neither 32 bytes nor base64 of 32 bytes (the
   *     secret is never echoed)
   */
  public static LocalKeyProvider fromSecret(String secret, Random random) {
    byte[] key = decode(secret);
    try {
      return new LocalKeyProvider(
          AtRestCipher.fromBase64Key(Base64.getEncoder().encodeToString(key), random));
    } finally {
      Arrays.fill(key, (byte) 0);
    }
  }

  private static byte[] decode(String secret) {
    byte[] raw = secret.getBytes(StandardCharsets.UTF_8);
    if (raw.length == KEY_BYTES) {
      return raw;
    }
    try {
      byte[] decoded = Base64.getDecoder().decode(secret.trim());
      if (decoded.length == KEY_BYTES) {
        return decoded;
      }
    } catch (IllegalArgumentException e) {
      // fall through to the length error below
    }
    throw new IllegalArgumentException(
        "ledger.tokenization.local-secret must be 32 bytes, or base64 of 32 bytes");
  }

  @Override
  public String name() {
    return NAME;
  }

  @Override
  public String wrap(byte[] dataKey, String tenantId) {
    return cipher.encrypt(Base64.getEncoder().encodeToString(dataKey), tenantId);
  }

  @Override
  public byte[] unwrap(String wrapped, String tenantId) {
    try {
      return Base64.getDecoder().decode(cipher.decrypt(wrapped, tenantId));
    } catch (IllegalStateException | IllegalArgumentException e) {
      throw new KeyUnavailableException("the tenant data key does not unwrap", e);
    }
  }
}
