package com.jblink.ledger.service.domain;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.Base64;
import java.util.Random;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * PII tokens (07 §8), a port of Blnk {@code internal/tokenization/tokenization.go}.
 *
 * <ul>
 *   <li>Standard: {@code base64(nonce || ciphertext || tag)}, AES-256-GCM with a 12-byte random
 *       nonce and no associated data, exactly as Blnk seals it.
 *   <li>Format-preserving: {@code FPT:<visible>:<standard token>}. {@code visible} keeps the
 *       value's shape: each code point at position {@code i} becomes, from byte {@code i mod 32} of
 *       {@code HMAC-SHA256(key, value)}, an upper-case letter for an upper-case ASCII letter, a
 *       lower-case one for a lower-case ASCII letter, a digit for a digit; anything else is kept.
 * </ul>
 *
 * Keys are per tenant, so a token of one tenant never opens under another's key (07 §3). Messages
 * never carry a value, a token or the key.
 */
public final class PiiTokenizer {

  /** The prefix of a format-preserving token. */
  public static final String FPT_PREFIX = "FPT:";

  public static final int KEY_BYTES = 32;
  private static final int NONCE_BYTES = 12;
  private static final int TAG_BITS = 128;
  private static final int TAG_BYTES = TAG_BITS / 8;

  private final SecretKeySpec key;
  private final Random random;

  private PiiTokenizer(byte[] key, Random random) {
    this.key = new SecretKeySpec(key, "AES");
    this.random = random;
  }

  /**
   * A tokenizer for one tenant's data key.
   *
   * @param key 32 bytes; copied, so the caller may wipe its array
   * @throws IllegalArgumentException for any other length
   */
  public static PiiTokenizer withKey(byte[] key, Random random) {
    if (key.length != KEY_BYTES) {
      throw new IllegalArgumentException("a tokenization key must be 32 bytes, got " + key.length);
    }
    return new PiiTokenizer(key.clone(), random);
  }

  /** A standard token. */
  public String tokenize(String value) {
    byte[] nonce = new byte[NONCE_BYTES];
    random.nextBytes(nonce);
    try {
      Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
      cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, nonce));
      byte[] sealed = cipher.doFinal(value.getBytes(StandardCharsets.UTF_8));
      byte[] out = Arrays.copyOf(nonce, NONCE_BYTES + sealed.length);
      System.arraycopy(sealed, 0, out, NONCE_BYTES, sealed.length);
      return Base64.getEncoder().encodeToString(out);
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException("tokenization failed", e);
    }
  }

  /** A format-preserving token, {@code FPT:<visible>:<standard token>}. */
  public String tokenizeFormatPreserving(String value) {
    return FPT_PREFIX + visible(hmac(value), value) + ":" + tokenize(value);
  }

  /**
   * The value behind a standard or format-preserving token (detected by the {@code FPT:} prefix).
   *
   * @throws InvalidTokenException if the token is malformed, was altered, or was sealed by another
   *     key
   */
  public String detokenize(String token) {
    String standard = token;
    if (token.startsWith(FPT_PREFIX)) {
      // The visible part may itself contain ':' (it keeps punctuation); base64 never does.
      int split = token.lastIndexOf(':');
      if (split < FPT_PREFIX.length() || token.indexOf(':', FPT_PREFIX.length()) < 0) {
        throw new InvalidTokenException("invalid format-preserving token");
      }
      standard = token.substring(split + 1);
    }
    byte[] in;
    try {
      in = Base64.getDecoder().decode(standard);
    } catch (IllegalArgumentException e) {
      throw new InvalidTokenException("token is not valid base64");
    }
    if (in.length < NONCE_BYTES + TAG_BYTES) {
      throw new InvalidTokenException("token too short");
    }
    try {
      Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
      cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, in, 0, NONCE_BYTES));
      byte[] plain = cipher.doFinal(in, NONCE_BYTES, in.length - NONCE_BYTES);
      return new String(plain, StandardCharsets.UTF_8);
    } catch (GeneralSecurityException e) {
      throw new InvalidTokenException("token failed authentication");
    }
  }

  private byte[] hmac(String value) {
    try {
      Mac mac = Mac.getInstance("HmacSHA256");
      mac.init(new SecretKeySpec(key.getEncoded(), "HmacSHA256"));
      return mac.doFinal(value.getBytes(StandardCharsets.UTF_8));
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException("tokenization failed", e);
    }
  }

  /** Blnk {@code generateTokenWithFormat}: Go ranges over runes, so this walks code points. */
  static String visible(byte[] seed, String value) {
    StringBuilder out = new StringBuilder(value.length());
    int[] codePoints = value.codePoints().toArray();
    for (int i = 0; i < codePoints.length; i++) {
      int c = codePoints[i];
      int b = seed[i % seed.length] & 0xFF;
      if (c >= 'A' && c <= 'Z') {
        out.append((char) ('A' + b % 26));
      } else if (c >= 'a' && c <= 'z') {
        out.append((char) ('a' + b % 26));
      } else if (c >= '0' && c <= '9') {
        out.append((char) ('0' + b % 10));
      } else {
        out.appendCodePoint(c);
      }
    }
    return out.toString();
  }

  /** A token that cannot be opened with this key; the message never names the value. */
  public static final class InvalidTokenException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    InvalidTokenException(String message) {
      super(message);
    }
  }
}
