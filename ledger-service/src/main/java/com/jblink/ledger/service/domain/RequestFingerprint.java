package com.jblink.ledger.service.domain;

import com.jblink.ledger.service.model.NewTransaction;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.jspecify.annotations.Nullable;

/**
 * The idempotency fingerprint of a {@code POST /transactions} request (03 §3.1, D-13): SHA-256 over
 * a canonical JSON form with a fixed field order, UTF-8, instants as RFC 3339 UTC and absent fields
 * as {@code null}. It covers every field that changes the transaction's effect and leaves out
 * {@code description}, {@code meta_data} and the reference itself. Indicators are taken as sent,
 * before they are resolved to balance ids; the amount is the resolved {@code precise_amount}
 * (AM-4), so {@code amount} and the equivalent {@code precise_amount} fingerprint alike.
 */
public final class RequestFingerprint {

  private RequestFingerprint() {}

  /** The fingerprint of a request without split lists. */
  public static byte[] of(NewTransaction request, BigInteger preciseAmount, long precision) {
    return of(request, preciseAmount, precision, null, null);
  }

  /**
   * The fingerprint of a request.
   *
   * @param sources the {@code sources[]} legs as sent (each a map of its JSON fields), or {@code
   *     null}
   * @param destinations the {@code destinations[]} legs, or {@code null}
   */
  public static byte[] of(
      NewTransaction request,
      BigInteger preciseAmount,
      long precision,
      @Nullable List<? extends Map<String, ?>> sources,
      @Nullable List<? extends Map<String, ?>> destinations) {
    return sha256(canonical(request, preciseAmount, precision, sources, destinations));
  }

  /** Whether a stored fingerprint matches; a missing one never does (TE-2b). */
  public static boolean matches(byte @Nullable [] stored, byte[] computed) {
    return stored != null && MessageDigest.isEqual(stored, computed);
  }

  static String canonical(NewTransaction request, BigInteger preciseAmount, long precision) {
    return canonical(request, preciseAmount, precision, null, null);
  }

  static String canonical(
      NewTransaction r,
      BigInteger preciseAmount,
      long precision,
      @Nullable List<? extends Map<String, ?>> sources,
      @Nullable List<? extends Map<String, ?>> destinations) {
    StringBuilder out = new StringBuilder(512).append('{');
    field(out, "precise_amount", preciseAmount, true);
    field(out, "precision", precision, false);
    field(out, "currency", r.currency(), false);
    field(out, "source", r.source(), false);
    field(out, "destination", r.destination(), false);
    field(out, "sources", sources, false);
    field(out, "destinations", destinations, false);
    field(out, "inflight", r.inflight(), false);
    field(out, "allow_overdraft", r.allowOverdraft(), false);
    field(out, "overdraft_limit", r.overdraftLimit(), false);
    field(out, "skip_queue", r.skipQueue(), false);
    field(out, "scheduled_for", r.scheduledFor(), false);
    field(out, "effective_date", r.effectiveDate(), false);
    field(out, "inflight_expiry_date", r.inflightExpiryDate(), false);
    field(out, "inflight_commit_date", r.inflightCommitDate(), false);
    return out.append('}').toString();
  }

  static byte[] sha256(String canonical) {
    try {
      return MessageDigest.getInstance("SHA-256")
          .digest(canonical.getBytes(StandardCharsets.UTF_8));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 is always available", e);
    }
  }

  private static void field(StringBuilder out, String name, @Nullable Object value, boolean first) {
    if (!first) {
      out.append(',');
    }
    string(out, name);
    out.append(':');
    value(out, value);
  }

  private static void value(StringBuilder out, @Nullable Object value) {
    switch (value) {
      case null -> out.append("null");
      case String s -> string(out, s);
      case Boolean b -> out.append(b);
      case BigInteger i -> out.append(i);
      case Long l -> out.append(l);
      case Integer i -> out.append(i);
      // Exact and canonical without expanding the digits: 1.50 and 15E-1 are both "15E-1".
      case BigDecimal d -> string(out, decimal(d));
      // Instant.toString is ISO-8601 in UTC, so every offset for one instant reads the same.
      case Instant t -> string(out, t.toString());
      case List<?> list -> {
        out.append('[');
        for (int i = 0; i < list.size(); i++) {
          if (i > 0) {
            out.append(',');
          }
          value(out, list.get(i));
        }
        out.append(']');
      }
      case Map<?, ?> map -> {
        out.append('{');
        boolean first = true;
        for (Map.Entry<String, ?> e : sorted(map).entrySet()) {
          field(out, e.getKey(), e.getValue(), first);
          first = false;
        }
        out.append('}');
      }
      default -> string(out, value.toString());
    }
  }

  private static Map<String, @Nullable Object> sorted(Map<?, ?> map) {
    Map<String, @Nullable Object> sorted = new TreeMap<>();
    map.forEach((k, v) -> sorted.put(String.valueOf(k), v));
    return sorted;
  }

  private static String decimal(BigDecimal d) {
    if (d.signum() == 0) {
      return "0";
    }
    BigDecimal stripped = d.stripTrailingZeros();
    return stripped.scale() == 0
        ? stripped.unscaledValue().toString()
        : stripped.unscaledValue() + "E" + -(long) stripped.scale();
  }

  private static void string(StringBuilder out, String s) {
    out.append('"');
    for (int i = 0; i < s.length(); i++) {
      char c = s.charAt(i);
      switch (c) {
        case '"' -> out.append("\\\"");
        case '\\' -> out.append("\\\\");
        case '\n' -> out.append("\\n");
        case '\r' -> out.append("\\r");
        case '\t' -> out.append("\\t");
        default -> {
          if (c < 0x20) {
            out.append(String.format("\\u%04x", (int) c));
          } else {
            out.append(c);
          }
        }
      }
    }
    out.append('"');
  }
}
