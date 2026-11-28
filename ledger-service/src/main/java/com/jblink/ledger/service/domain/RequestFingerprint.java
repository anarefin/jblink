package com.jblink.ledger.service.domain;

import com.jblink.ledger.common.util.Money;
import com.jblink.ledger.service.model.NewTransaction;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import org.jspecify.annotations.Nullable;

/**
 * The request fingerprint of D-13 (03 §3.1): SHA-256 over a canonical serialization of the fields
 * that define the transfer, in a fixed order, UTF-8, timestamps in RFC 3339 UTC and absent fields
 * as {@code null}. {@code description} and {@code meta_data} are left out, and indicators count as
 * sent. {@code sources} / {@code destinations} are {@code null} until splits (ticket 10) carry
 * them.
 */
public final class RequestFingerprint {

  private RequestFingerprint() {}

  /** {@code preciseAmount} is the amount after AM-4 resolution. */
  public static byte[] of(NewTransaction t, BigInteger preciseAmount) {
    StringBuilder canonical = new StringBuilder();
    field(canonical, "precise_amount", preciseAmount.toString());
    field(canonical, "precision", Long.toString(Money.normalizePrecision(t.precision())));
    field(canonical, "currency", t.currency());
    field(canonical, "source", t.source());
    field(canonical, "destination", t.destination());
    field(canonical, "sources", null);
    field(canonical, "destinations", null);
    field(canonical, "inflight", Boolean.toString(t.inflight()));
    field(canonical, "allow_overdraft", Boolean.toString(t.allowOverdraft()));
    field(canonical, "overdraft_limit", decimal(t.overdraftLimit()));
    field(canonical, "skip_queue", Boolean.toString(t.skipQueue()));
    field(canonical, "scheduled_for", instant(t.scheduledFor()));
    field(canonical, "effective_date", instant(t.effectiveDate()));
    field(canonical, "inflight_expiry_date", instant(t.inflightExpiryDate()));
    field(canonical, "inflight_commit_date", instant(t.inflightCommitDate()));
    try {
      return MessageDigest.getInstance("SHA-256")
          .digest(canonical.toString().getBytes(StandardCharsets.UTF_8));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 is always available", e);
    }
  }

  /** Length-prefixed, so no value can imitate a field boundary. */
  private static void field(StringBuilder out, String name, @Nullable String value) {
    out.append(name).append('=');
    if (value == null) {
      out.append("null");
    } else {
      out.append(value.length()).append(':').append(value);
    }
    out.append('\n');
  }

  private static @Nullable String instant(@Nullable Instant value) {
    return value == null ? null : value.toString();
  }

  private static String decimal(BigDecimal value) {
    return value.signum() == 0 ? "0" : value.stripTrailingZeros().toPlainString();
  }
}
