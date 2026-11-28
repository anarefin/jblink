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
 * PII tokens (07 §8), a port of Jblink {@code internal/tokenization/tokenization.go}.
 *
 * <ul>
 *   <li>Standard: {@code base64(nonce || ciphertext || tag)}, AES-256-GCM with a 12-byte random
 *       nonce and no associated data, exactly as Jblink seals it.
 *   <li>Format-preserving: {@code FPT:<visible>:<standard token>}. {@code visible} keeps the
 *       value's shape: each code point at position {@code i} becomes, from byte {@code i mod 32} of
 *       {@code HMAC-SHA256(hmacKey, value)}, an ASCII upper-case letter for an upper-case letter,
 *       an ASCII lower-case letter for any other letter, an ASCII digit for any digit; anything
 *       else (punctuation, spaces, symbols) is kept.
 * </ul>
 *
 * Two deliberate departures from Jblink (security review of ticket 29): Jblink copies non-ASCII
 * letters and digits through unchanged, which leaks them; here every code point for which {@link
 * Character#isLetterOrDigit} holds is masked. And Jblink reuses the AES key as the HMAC key; here
 * {@code hmacKey = HKDF-SHA256(data key, salt = none, info = "jblink-ledger/fpt-hmac/v1", L = 32)}
 * (RFC 5869), so the two uses never share a key.
 *
 * <p>Keys are per tenant, so a token of one tenant never opens under another's key (07 §3).
 * Messages never carry a value, a token or the key.
 */
public final class PiiTokenizer {

  /** The prefix of a format-preserving token. */
  public static final String FPT_PREFIX = "FPT:";

  public static final int KEY_BYTES = 32;
  private static final int NONCE_BYTES = 12;
  private static final int TAG_BITS = 128;
  private static final int TAG_BYTES = TAG_BITS / 8;

  /** HKDF {@code info} for the format-preserving HMAC key. */
  static final byte[] FPT_HMAC_INFO = "jblink-ledger/fpt-hmac/v1".getBytes(StandardCharsets.UTF_8);

  private final SecretKeySpec key;
  private final SecretKeySpec hmacKey;
  private final Random random;

  private PiiTokenizer(byte[] key, Random random) {
    this.key = new SecretKeySpec(key, "AES");
    byte[] derived = hkdfSha256(key, FPT_HMAC_INFO);
    this.hmacKey = new SecretKeySpec(derived, "HmacSHA256");
    Arrays.fill(derived, (byte) 0);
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
      mac.init(hmacKey);
      return mac.doFinal(value.getBytes(StandardCharsets.UTF_8));
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException("tokenization failed", e);
    }
  }

  /**
   * RFC 5869 HKDF-SHA256 with no salt (a hash-length string of zeros) and one output block: {@code
   * PRK = HMAC(0^32, ikm)}, {@code OKM = HMAC(PRK, info || 0x01)}.
   */
  static byte[] hkdfSha256(byte[] ikm, byte[] info) {
    try {
      Mac extract = Mac.getInstance("HmacSHA256");
      extract.init(new SecretKeySpec(new byte[32], "HmacSHA256"));
      byte[] prk = extract.doFinal(ikm);
      Mac expand = Mac.getInstance("HmacSHA256");
      expand.init(new SecretKeySpec(prk, "HmacSHA256"));
      Arrays.fill(prk, (byte) 0);
      expand.update(info);
      expand.update((byte) 1);
      return expand.doFinal();
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException("key derivation failed", e);
    }
  }

  /**
   * The shape-keeping mask, after Jblink {@code generateTokenWithFormat} (which ranges over runes,
   * so this walks code points), but masking every letter and digit, not only ASCII ones.
   */
  static String visible(byte[] seed, String value) {
    StringBuilder out = new StringBuilder(value.length());
    int[] codePoints = value.codePoints().toArray();
    for (int i = 0; i < codePoints.length; i++) {
      int c = codePoints[i];
      int b = seed[i % seed.length] & 0xFF;
      if (Character.isUpperCase(c)) {
        out.append((char) ('A' + b % 26));
      } else if (Character.isLetter(c)) {
        out.append((char) ('a' + b % 26));
      } else if (Character.isDigit(c)) {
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
