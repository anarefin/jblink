package com.jblink.ledger.service.domain;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.temporal.ChronoField;
import java.util.HexFormat;
import org.jspecify.annotations.Nullable;

/**
 * The transaction hash chain's link hash (03 §13; Jblink {@code model/chain.go:53} {@code
 * ComputeChainHash}): {@code sha256_hex(prev|transaction_id|source|destination|amount|
 * precise_amount|currency|status|reference|created_at)}, UTF-8, with a NULL column as the empty
 * string, the amounts as PostgreSQL renders {@code NUMERIC::text}, and {@code created_at} in Go's
 * RFC 3339 nano format in UTC (fraction trimmed of trailing zeros, omitted when zero).
 */
public final class ChainHash {

  /** The head of every tenant's chain before its first link: 64 zeros. */
  public static final String GENESIS = "0".repeat(64);

  private static final DateTimeFormatter RFC3339_NANO =
      new DateTimeFormatterBuilder()
          .appendPattern("uuuu-MM-dd'T'HH:mm:ss")
          .appendFraction(ChronoField.NANO_OF_SECOND, 0, 9, true)
          .appendLiteral('Z')
          .toFormatter()
          .withZone(ZoneOffset.UTC);

  private ChainHash() {}

  /**
   * The sealed, immutable columns of one transaction row.
   *
   * @param amount {@code amount::text}
   * @param preciseAmount {@code precise_amount::text}
   */
  public record Fields(
      String transactionId,
      @Nullable String source,
      @Nullable String destination,
      String amount,
      String preciseAmount,
      String currency,
      String status,
      String reference,
      Instant createdAt) {

    public Fields withCreatedAt(Instant at) {
      return new Fields(
          transactionId,
          source,
          destination,
          amount,
          preciseAmount,
          currency,
          status,
          reference,
          at);
    }
  }

  /** The link hash of {@code row} chained onto {@code prevHash}. */
  public static String compute(String prevHash, Fields row) {
    String canonical =
        String.join(
            "|",
            prevHash,
            row.transactionId(),
            empty(row.source()),
            empty(row.destination()),
            row.amount(),
            row.preciseAmount(),
            row.currency(),
            row.status(),
            row.reference(),
            rfc3339Nano(row.createdAt()));
    return HexFormat.of().formatHex(sha256().digest(canonical.getBytes(StandardCharsets.UTF_8)));
  }

  /** Go's {@code time.RFC3339Nano} of {@code at} in UTC. */
  public static String rfc3339Nano(Instant at) {
    return RFC3339_NANO.format(at);
  }

  private static String empty(@Nullable String value) {
    return value == null ? "" : value;
  }

  private static MessageDigest sha256() {
    try {
      return MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 is unavailable", e);
    }
  }
}
