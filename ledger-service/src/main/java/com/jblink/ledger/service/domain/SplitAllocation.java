package com.jblink.ledger.service.domain;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.ValidationException;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * The split allocation of 03 §5, a port of Blnk {@code CalculateDistributionsPrecise} and {@code
 * SplitTransactionPrecise} ({@code model/transaction.go}). All arithmetic is exact {@link
 * BigDecimal}; Blnk's float parsing of a distribution gives the same value for any input of up to
 * 15 significant digits. Where Blnk picks the "largest" share by iterating a Go map, this picks the
 * first largest in request order, so the same input always gives the same legs.
 *
 * <p>Beyond Blnk: more than one {@code left} entry, and a {@code left} share that would go negative
 * (fixed plus percentage shares above the total), or shares that are all zero so the total cannot
 * be placed, are refused rather than producing legs that do not move the recorded amount. Every
 * failure is {@code TXN_INVALID_DISTRIBUTION} (06 §3).
 */
public final class SplitAllocation {

  static final String EXCEEDS = "total distributions exceed 100% or total amount";
  static final String UNCOVERED = "distributions do not cover the transaction amount";
  static final String MULTIPLE_LEFT = "multiple identifiers with 'left' distribution";
  static final String NEGATIVE = "distribution cannot be negative";
  static final String FIXED_EXCEEDS = "fixed amount exceeds remaining transaction amount";
  static final String BAD_PRECISE =
      "invalid precise_distribution format: must be an integer value in minor units";
  static final String BAD_FIXED = "invalid fixed amount format";
  static final String BAD_PERCENT = "invalid percentage format";

  private static final String LEFT = "left";
  private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

  /** Distributions beyond these bounds are not amounts anyone means; refuse before multiplying. */
  private static final int MAX_DIGITS = 40;

  private SplitAllocation() {}

  /**
   * One entry of {@code sources} or {@code destinations} (01 §3.4). Absent strings are {@code ""},
   * as Go's zero value.
   */
  public record Share(String identifier, String distribution, String preciseDistribution) {

    boolean isLeft() {
      return LEFT.equals(distribution) || LEFT.equals(preciseDistribution);
    }

    boolean isPercentage() {
      return distribution.endsWith("%");
    }
  }

  /** One leg: the balance on the split side and the minor units it moves. */
  public record Leg(String identifier, BigInteger amount) {}

  /**
   * 03 §5 step 10: the legs in the caller's order, a repeated identifier once, an identifier that
   * got no share (a zero fixed amount) not at all. A leg may be zero.
   */
  public static List<Leg> legs(BigInteger total, List<Share> shares, long precision) {
    Map<String, BigInteger> amounts = distribute(total, shares, precision);
    List<Leg> legs = new ArrayList<>();
    Set<String> emitted = new LinkedHashSet<>();
    for (Share s : shares) {
      BigInteger amount = amounts.get(s.identifier());
      if (amount != null && emitted.add(s.identifier())) {
        legs.add(new Leg(s.identifier(), amount));
      }
    }
    return legs;
  }

  /** 03 §5 steps 1-9: the minor units of each identifier, summing to {@code total}. */
  public static Map<String, BigInteger> distribute(
      BigInteger total, List<Share> shares, long precision) {
    if (shares.stream().filter(Share::isLeft).count() > 1) {
      throw invalid(MULTIPLE_LEFT);
    }
    Map<String, BigInteger> result = new LinkedHashMap<>();
    // Step 1.
    if (total.signum() == 0) {
      shares.forEach(s -> result.put(s.identifier(), BigInteger.ZERO));
      return result;
    }
    // Step 2.
    if (total.signum() > 0 && total.compareTo(BigInteger.ONE) <= 0 && !shares.isEmpty()) {
      for (int i = shares.size() - 1; i >= 1; i--) {
        result.put(shares.get(i).identifier(), BigInteger.ZERO);
      }
      result.put(shares.getFirst().identifier(), total);
      return result;
    }

    BigDecimal totalDec = new BigDecimal(total);
    BigDecimal amountLeft = totalDec;
    BigDecimal precisionDec = BigDecimal.valueOf(precision);

    // Step 3: fixed amounts.
    Map<String, BigDecimal> fixed = new LinkedHashMap<>();
    BigDecimal fixedTotal = BigDecimal.ZERO;
    for (Share s : shares) {
      if (s.isLeft() || s.isPercentage()) {
        continue;
      }
      BigDecimal amount = fixedAmount(s, precisionDec);
      if (amount.signum() < 0) {
        throw invalid(NEGATIVE);
      }
      if (amount.signum() == 0) {
        continue;
      }
      if (amount.compareTo(amountLeft) > 0) {
        throw invalid(FIXED_EXCEEDS);
      }
      fixed.put(s.identifier(), amount);
      fixedTotal = fixedTotal.add(amount);
      amountLeft = amountLeft.subtract(amount);
    }

    // Step 4: percentages.
    Map<String, BigDecimal> percent = new LinkedHashMap<>();
    BigDecimal totalPercentage = BigDecimal.ZERO;
    for (Share s : shares) {
      if (s.isLeft() || !s.isPercentage()) {
        continue;
      }
      BigDecimal pct =
          decimal(s.distribution().substring(0, s.distribution().length() - 1), BAD_PERCENT);
      if (pct.signum() < 0) {
        throw invalid(NEGATIVE);
      }
      totalPercentage = totalPercentage.add(pct);
      BigDecimal raw = totalDec.multiply(pct).movePointLeft(2);
      boolean belowOneUnit = raw.signum() > 0 && raw.compareTo(BigDecimal.ONE) < 0;
      percent.put(s.identifier(), belowOneUnit ? BigDecimal.ZERO : raw);
    }

    // Step 5.
    if (totalPercentage.compareTo(HUNDRED) > 0 || fixedTotal.compareTo(totalDec) > 0) {
      throw invalid(EXCEEDS);
    }

    // Step 6: the rounding gap of the percentages goes to the largest one.
    if (!percent.isEmpty()) {
      BigDecimal target = totalDec.multiply(totalPercentage).movePointLeft(2);
      BigDecimal current = percent.values().stream().reduce(BigDecimal.ZERO, BigDecimal::add);
      BigDecimal diff = target.subtract(current);
      if (diff.signum() != 0) {
        String largest = largestShare(shares, percent);
        if (largest != null) {
          percent.merge(largest, diff, BigDecimal::add);
        }
      }
    }

    // Step 7.
    fixed.forEach((id, amount) -> result.put(id, amount.toBigInteger()));
    for (Map.Entry<String, BigDecimal> e : percent.entrySet()) {
      result.put(e.getKey(), e.getValue().toBigInteger());
      amountLeft = amountLeft.subtract(e.getValue());
    }

    // Step 8.
    for (Share s : shares) {
      if (!s.isLeft()) {
        continue;
      }
      if (result.containsKey(s.identifier())) {
        throw invalid(MULTIPLE_LEFT);
      }
      result.put(s.identifier(), amountLeft.toBigInteger());
      break;
    }

    // Step 9: any final difference goes to the largest result.
    BigInteger sum = result.values().stream().reduce(BigInteger.ZERO, BigInteger::add);
    if (sum.compareTo(total) != 0) {
      String largest = largestResult(shares, result);
      if (largest != null) {
        result.merge(largest, total.subtract(sum), BigInteger::add);
      }
    }

    if (result.values().stream().anyMatch(v -> v.signum() < 0)) {
      throw invalid(EXCEEDS);
    }
    // No positive share to take the difference (only zero shares): Blnk would move less than the
    // transaction records.
    if (result.values().stream().reduce(BigInteger.ZERO, BigInteger::add).compareTo(total) != 0) {
      throw invalid(UNCOVERED);
    }
    return result;
  }

  /** The first percentage share in request order holding the largest positive value. */
  private static @Nullable String largestShare(List<Share> shares, Map<String, BigDecimal> values) {
    String key = null;
    BigDecimal max = BigDecimal.ZERO;
    for (Share s : shares) {
      BigDecimal v = values.get(s.identifier());
      if (v != null && v.compareTo(max) > 0) {
        max = v;
        key = s.identifier();
      }
    }
    return key;
  }

  /** The first result in request order holding the largest positive value. */
  private static @Nullable String largestResult(
      List<Share> shares, Map<String, BigInteger> values) {
    String key = null;
    BigInteger max = BigInteger.ZERO;
    for (Share s : shares) {
      BigInteger v = values.get(s.identifier());
      if (v != null && v.compareTo(max) > 0) {
        max = v;
        key = s.identifier();
      }
    }
    return key;
  }

  private static BigDecimal fixedAmount(Share s, BigDecimal precision) {
    if (!s.preciseDistribution().isEmpty()) {
      try {
        return BigDecimal.valueOf(Long.parseLong(s.preciseDistribution()));
      } catch (NumberFormatException e) {
        throw invalid(BAD_PRECISE);
      }
    }
    if (!s.distribution().isEmpty()) {
      return decimal(s.distribution(), BAD_FIXED).multiply(precision);
    }
    return BigDecimal.ZERO;
  }

  /** A bounded decimal, so later arithmetic on it stays small. */
  private static BigDecimal decimal(String value, String message) {
    BigDecimal parsed;
    try {
      parsed = new BigDecimal(value);
    } catch (NumberFormatException e) {
      throw invalid(message);
    }
    if (Math.abs(parsed.scale()) > MAX_DIGITS || parsed.precision() > MAX_DIGITS) {
      throw invalid(message);
    }
    return parsed;
  }

  private static ValidationException invalid(String message) {
    return new ValidationException(ErrorCode.TXN_INVALID_DISTRIBUTION, message);
  }
}
