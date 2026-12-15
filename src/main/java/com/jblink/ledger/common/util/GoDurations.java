package com.jblink.ledger.common.util;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.time.Duration;
import java.util.Map;

/**
 * Go-style durations, as Jblink's API takes them ({@code POST /transactions/recover?threshold=5m},
 * 05 §5): a port of Go {@code time.ParseDuration} and {@code time.Duration.String}. Exact decimal
 * arithmetic on nanoseconds; Go's overflow bound (about 290 years) is enforced.
 */
public final class GoDurations {

  private static final Map<String, Long> UNITS =
      Map.of(
          "ns", 1L,
          "us", 1_000L,
          "µs", 1_000L, // U+00B5
          "μs", 1_000L, // U+03BC
          "ms", 1_000_000L,
          "s", 1_000_000_000L,
          "m", 60_000_000_000L,
          "h", 3_600_000_000_000L);

  private static final BigInteger MAX_NANOS = BigInteger.valueOf(Long.MAX_VALUE);

  private GoDurations() {}

  /**
   * Parses {@code text} as Go does: an optional sign, then one or more decimal numbers, each with
   * an optional fraction and a unit ({@code ns us µs ms s m h}), such as {@code 300ms}, {@code
   * -1.5h} or {@code 2h45m}. {@code 0} alone needs no unit.
   *
   * @throws IllegalArgumentException with Go's message, {@code time: invalid duration "x"}
   */
  public static Duration parse(String text) {
    String s = text;
    boolean negative = false;
    if (!s.isEmpty() && (s.charAt(0) == '-' || s.charAt(0) == '+')) {
      negative = s.charAt(0) == '-';
      s = s.substring(1);
    }
    if (s.equals("0")) {
      return Duration.ZERO;
    }
    if (s.isEmpty()) {
      throw invalid(text);
    }
    BigDecimal total = BigDecimal.ZERO;
    int i = 0;
    while (i < s.length()) {
      int start = i;
      while (i < s.length() && isDigit(s.charAt(i))) {
        i++;
      }
      boolean whole = i > start;
      int fractionStart = i;
      if (i < s.length() && s.charAt(i) == '.') {
        i++;
        fractionStart = i;
        while (i < s.length() && isDigit(s.charAt(i))) {
          i++;
        }
      }
      boolean fraction = i > fractionStart && s.charAt(fractionStart - 1) == '.';
      if (!whole && !fraction) {
        throw invalid(text);
      }
      BigDecimal number = new BigDecimal(normalized(s.substring(start, i)));
      int unitStart = i;
      while (i < s.length() && s.charAt(i) != '.' && !isDigit(s.charAt(i))) {
        i++;
      }
      if (unitStart == i) {
        throw new IllegalArgumentException("time: missing unit in duration " + quoted(text));
      }
      String unit = s.substring(unitStart, i);
      Long nanos = UNITS.get(unit);
      if (nanos == null) {
        throw new IllegalArgumentException(
            "time: unknown unit " + quoted(unit) + " in duration " + quoted(text));
      }
      total = total.add(number.multiply(BigDecimal.valueOf(nanos)));
    }
    BigInteger nanos = total.setScale(0, RoundingMode.DOWN).toBigIntegerExact();
    if (nanos.compareTo(MAX_NANOS) > 0) {
      throw invalid(text);
    }
    long n = nanos.longValueExact();
    return Duration.ofNanos(negative ? -n : n);
  }

  /** The duration as Go prints it: {@code 24h0m0s}, {@code 5m0s}, {@code 1.5s}, {@code 300ms}. */
  public static String format(Duration duration) {
    if (duration.isZero()) {
      return "0s";
    }
    boolean negative = duration.isNegative();
    BigInteger nanos =
        BigInteger.valueOf(duration.getSeconds())
            .multiply(BigInteger.valueOf(1_000_000_000L))
            .add(BigInteger.valueOf(duration.getNano()))
            .abs();
    StringBuilder out = new StringBuilder(negative ? "-" : "");
    if (nanos.compareTo(BigInteger.valueOf(1_000_000_000L)) < 0) {
      long n = nanos.longValueExact();
      if (n < 1_000L) {
        out.append(n).append("ns");
      } else if (n < 1_000_000L) {
        out.append(decimal(n, 1_000L)).append("µs");
      } else {
        out.append(decimal(n, 1_000_000L)).append("ms");
      }
      return out.toString();
    }
    BigInteger[] hours = nanos.divideAndRemainder(BigInteger.valueOf(3_600_000_000_000L));
    BigInteger[] minutes = hours[1].divideAndRemainder(BigInteger.valueOf(60_000_000_000L));
    if (hours[0].signum() > 0) {
      out.append(hours[0]).append('h');
    }
    if (hours[0].signum() > 0 || minutes[0].signum() > 0) {
      out.append(minutes[0]).append('m');
    }
    out.append(decimal(minutes[1].longValueExact(), 1_000_000_000L)).append('s');
    return out.toString();
  }

  private static boolean isDigit(char c) {
    return c >= '0' && c <= '9';
  }

  private static String decimal(long value, long unit) {
    return BigDecimal.valueOf(value)
        .divide(BigDecimal.valueOf(unit))
        .stripTrailingZeros()
        .toPlainString();
  }

  /** {@code .5} and {@code 5.} as {@link BigDecimal} accepts them. */
  private static String normalized(String number) {
    String n = number.startsWith(".") ? "0" + number : number;
    return n.endsWith(".") ? n + "0" : n;
  }

  private static IllegalArgumentException invalid(String text) {
    return new IllegalArgumentException("time: invalid duration " + quoted(text));
  }

  private static String quoted(String s) {
    return "\"" + s + "\"";
  }
}
