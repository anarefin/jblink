package com.jblink.ledger.service.domain;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.Base64;
import java.util.Random;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Encrypts tenant secrets at rest (02 §2.1, D-11): AES-256-GCM with a 12-byte random nonce and the
 * tenant id as associated data, stored as {@code v1:<base64(nonce || ciphertext || tag)>}.
 */
public final class AtRestCipher {

  private static final String VERSION = "v1:";
  private static final int KEY_BYTES = 32;
  private static final int NONCE_BYTES = 12;
  private static final int TAG_BITS = 128;

  private final SecretKeySpec key;
  private final Random random;

  private AtRestCipher(byte[] key, Random random) {
    this.key = new SecretKeySpec(key, "AES");
    this.random = random;
  }

  /**
   * A cipher for the given key.
   *
   * @param base64Key 32 bytes, standard base64
   * @throws IllegalArgumentException if the key is not valid base64 or not 32 bytes (the key is
   *     never echoed)
   */
  public static AtRestCipher fromBase64Key(String base64Key, Random random) {
    byte[] raw;
    try {
      raw = Base64.getDecoder().decode(base64Key.trim());
    } catch (IllegalArgumentException e) {
      throw new IllegalArgumentException("the at-rest encryption key must be base64", e);
    }
    if (raw.length != KEY_BYTES) {
      throw new IllegalArgumentException(
          "the at-rest encryption key must be 32 bytes (base64), got " + raw.length);
    }
    return new AtRestCipher(raw, random);
  }

  public String encrypt(String plaintext, String tenantId) {
    byte[] nonce = new byte[NONCE_BYTES];
    random.nextBytes(nonce);
    try {
      Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
      cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, nonce));
      cipher.updateAAD(tenantId.getBytes(StandardCharsets.UTF_8));
      byte[] sealed = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
      byte[] out = Arrays.copyOf(nonce, NONCE_BYTES + sealed.length);
      System.arraycopy(sealed, 0, out, NONCE_BYTES, sealed.length);
      return VERSION + Base64.getEncoder().encodeToString(out);
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException("encryption failed", e);
    }
  }

  /**
   * Opens a value sealed by {@link #encrypt}.
   *
   * @throws IllegalStateException if the value was not sealed by this key for this tenant
   */
  public String decrypt(String stored, String tenantId) {
    if (!stored.startsWith(VERSION)) {
      throw new IllegalStateException("unsupported ciphertext format");
    }
    try {
      byte[] in = Base64.getDecoder().decode(stored.substring(VERSION.length()));
      Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
      cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, in, 0, NONCE_BYTES));
      cipher.updateAAD(tenantId.getBytes(StandardCharsets.UTF_8));
      byte[] plain = cipher.doFinal(in, NONCE_BYTES, in.length - NONCE_BYTES);
      return new String(plain, StandardCharsets.UTF_8);
    } catch (GeneralSecurityException | IllegalArgumentException e) {
      throw new IllegalStateException("decryption failed", e);
    }
  }
}
