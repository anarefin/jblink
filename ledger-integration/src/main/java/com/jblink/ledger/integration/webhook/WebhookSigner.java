package com.jblink.ledger.integration.webhook;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Webhook signing (07 §9, D-11; Jblink {@code webhooks.go:76-129}): {@code X-Jblink-Signature =
 * hex(HMAC_SHA256(secret, timestamp + "." + body))} with {@code X-Jblink-Timestamp = <unix
 * seconds>}. Shared by the webhook sender and the hook caller (ticket 27).
 */
public final class WebhookSigner {

  public static final String SIGNATURE_HEADER = "X-Jblink-Signature";
  public static final String TIMESTAMP_HEADER = "X-Jblink-Timestamp";

  private static final String ALGORITHM = "HmacSHA256";

  private WebhookSigner() {}

  /** The lowercase hex signature of {@code body} sent at {@code unixSeconds}. */
  public static String sign(String secret, long unixSeconds, String body) {
    try {
      Mac mac = Mac.getInstance(ALGORITHM);
      mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), ALGORITHM));
      byte[] digest = mac.doFinal((unixSeconds + "." + body).getBytes(StandardCharsets.UTF_8));
      return HexFormat.of().formatHex(digest);
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException("HMAC-SHA256 is unavailable", e);
    }
  }

  /** Whether {@code signature} is the signature of {@code body}, compared in constant time. */
  public static boolean verify(String secret, long unixSeconds, String body, String signature) {
    byte[] expected = sign(secret, unixSeconds, body).getBytes(StandardCharsets.US_ASCII);
    return MessageDigest.isEqual(expected, signature.getBytes(StandardCharsets.US_ASCII));
  }
}
