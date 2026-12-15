package com.jblink.ledger.service.domain;

import com.jblink.ledger.common.util.Money;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * {@code hash = sha256_hex(amount_str + reference + currency + source + destination)} (01 §3.3,
 * Jblink {@code model/model.go:69}). Not unique. Jblink hashes before resolving indicators and
 * before deriving the amount from {@code precise_amount}, so the inputs are the request's own
 * values.
 */
public final class TransactionHash {

  private TransactionHash() {}

  /** {@code amount} is written as Go's {@code FormatFloat(amount, 'f', -1, 64)} would. */
  public static String of(
      BigDecimal amount, String reference, String currency, String source, String destination) {
    return sha256Hex(Money.plain(amount) + reference + currency + source + destination);
  }

  static String sha256Hex(String data) {
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256").digest(data.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 is always available", e);
    }
  }
}
