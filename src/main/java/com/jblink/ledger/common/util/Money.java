package com.jblink.ledger.common.util;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.MathContext;
import java.math.RoundingMode;

/**
 * Minor-unit money arithmetic (01 §2). Amounts are stored as integer minor units ({@link
 * BigInteger}, AM-1); {@code precision} is a scale factor such as 100, not a count of decimals
 * (AM-2). Nothing here passes through {@code double}.
 */
public final class Money {

  /** AM-6: Jblink's float64 input limit. */
  public static final int MAX_SIGNIFICANT_DIGITS = 15;

  /** The finest fraction a request decimal may carry, as {@code |scale|} after trimming zeros. */
  public static final int MAX_SCALE = 100;

  /**
   * {@code precise_amount} is {@code NUMERIC(78,0)}: no request decimal needs more whole digits.
   */
  public static final int MAX_INTEGER_DIGITS = 78;

  private Money() {}

  /**
   * The guard every request decimal passes before any expansion ({@code toPlainString}, {@code
   * toBigInteger*}, arithmetic): a short JSON number such as {@code 1e999999999} or {@code
   * 1e-999999999} would otherwise become a billion-digit string or {@link BigInteger}. Bounded
   * means at most {@link #MAX_SCALE} fractional digits and {@link #MAX_INTEGER_DIGITS} whole digits
   * once trailing zeros are trimmed. Only {@code precision()} and {@code scale()} are read; {@code
   * stripTrailingZeros} costs the length of the unscaled digits, which the request size cap bounds.
   */
  public static boolean isBounded(BigDecimal value) {
    return isBounded(value, MAX_SCALE, MAX_INTEGER_DIGITS);
  }

  /**
   * {@link #isBounded(BigDecimal)} with tighter limits for a field that needs them (statement
   * amounts, matching-rule drift): at most {@code maxScale} fractional and {@code maxIntegerDigits}
   * whole digits once trailing zeros are trimmed. The same cheap checks only, so it is safe on any
   * parsed decimal; {@code maxScale} and {@code maxIntegerDigits} must not exceed {@link
   * #MAX_SCALE} and {@link #MAX_INTEGER_DIGITS}.
   */
  public static boolean isBounded(BigDecimal value, int maxScale, int maxIntegerDigits) {
    if (maxScale > MAX_SCALE || maxIntegerDigits > MAX_INTEGER_DIGITS) {
      throw new IllegalArgumentException("limits beyond Money.MAX_SCALE / MAX_INTEGER_DIGITS");
    }
    if (value.signum() == 0) {
      return true;
    }
    BigDecimal trimmed;
    try {
      trimmed = value.stripTrailingZeros();
    } catch (ArithmeticException scaleOverflow) {
      return false;
    }
    long scale = trimmed.scale();
    return scale <= maxScale
        && -scale <= MAX_SCALE
        && trimmed.precision() - scale <= maxIntegerDigits;
  }

  /**
   * The digits left of the point in the plain form (at least 1, as in {@code "0.5"}); bounded input
   * only.
   */
  public static int integerDigits(BigDecimal value) {
    if (bounded(value).signum() == 0) {
      return 1;
    }
    BigDecimal trimmed = value.stripTrailingZeros();
    return (int) Math.max(1L, (long) trimmed.precision() - trimmed.scale());
  }

  /** AM-2: a missing or 0 precision means 1. */
  public static long normalizePrecision(long precision) {
    return precision == 0 ? 1 : precision;
  }

  /**
   * AM-4 and AM-8: {@code round_half_away_from_zero(amount × precision)} ({@code model.go:429}).
   */
  public static BigInteger preciseAmount(BigDecimal amount, long precision) {
    return bounded(amount)
        .multiply(BigDecimal.valueOf(positive(precision)))
        .setScale(0, RoundingMode.HALF_UP)
        .toBigIntegerExact();
  }

  /**
   * A request's {@code precise_amount} as minor units: the bounded conversion every caller shares.
   * Whether it is bounded, integral and at most {@link #MAX_INTEGER_DIGITS} digits ({@code
   * NUMERIC(78,0)}) is read before any {@link BigInteger} is built, so an unvalidated {@code
   * 1e999999999} cannot expand.
   *
   * @throws IllegalArgumentException when {@code precise} is out of range or not an integer; the
   *     web validation refuses such input first, with its own message
   */
  public static BigInteger preciseInteger(BigDecimal precise) {
    if (!isBounded(precise) || integerDigits(precise) > MAX_INTEGER_DIGITS) {
      throw new IllegalArgumentException("precise amount outside the accepted range");
    }
    if (precise.signum() == 0) {
      return BigInteger.ZERO;
    }
    BigDecimal trimmed = precise.stripTrailingZeros();
    if (trimmed.scale() > 0) {
      throw new IllegalArgumentException("precise amount must be an integer");
    }
    return trimmed.toBigIntegerExact();
  }

  /** Whether {@code precise} is bounded and a whole number (see {@link #preciseInteger}). */
  public static boolean isPreciseInteger(BigDecimal precise) {
    return isBounded(precise)
        && integerDigits(precise) <= MAX_INTEGER_DIGITS
        && (precise.signum() == 0 || precise.stripTrailingZeros().scale() <= 0);
  }

  /**
   * AM-5: {@code precise / precision} as an exact decimal; a non-terminating quotient (precision 3)
   * is rounded to 34 significant digits.
   */
  public static BigDecimal amount(BigInteger preciseAmount, long precision) {
    BigDecimal numerator = new BigDecimal(preciseAmount);
    BigDecimal divisor = BigDecimal.valueOf(positive(precision));
    BigDecimal quotient;
    try {
      quotient = numerator.divide(divisor);
    } catch (ArithmeticException nonTerminating) {
      quotient = numerator.divide(divisor, MathContext.DECIMAL128);
    }
    return quotient.signum() == 0 ? BigDecimal.ZERO : quotient.stripTrailingZeros();
  }

  /** AM-5: the exact {@code amount_string}. */
  public static String amountString(BigInteger preciseAmount, long precision) {
    return plain(amount(preciseAmount, precision));
  }

  /** The shortest plain decimal, as Go's {@code FormatFloat(x, 'f', -1, 64)} writes it. */
  public static String plain(BigDecimal value) {
    return value.signum() == 0 ? "0" : value.stripTrailingZeros().toPlainString();
  }

  /**
   * AM-6, as Jblink counts them ({@code api/model/model.go:312}): the digits of the plain decimal
   * without its point and leading zeros, so an integer's trailing zeros count. Computed from {@code
   * precision} and {@code scale}, never the plain string; bounded input only.
   */
  public static int significantDigits(BigDecimal amount) {
    if (bounded(amount).signum() == 0) {
      return 0;
    }
    BigDecimal trimmed = amount.stripTrailingZeros();
    int scale = trimmed.scale();
    return scale < 0 ? trimmed.precision() - scale : trimmed.precision();
  }

  private static BigDecimal bounded(BigDecimal value) {
    if (!isBounded(value)) {
      throw new IllegalArgumentException("decimal outside the accepted magnitude window");
    }
    return value;
  }

  private static long positive(long precision) {
    if (precision < 1) {
      throw new IllegalArgumentException("precision must be a positive integer: " + precision);
    }
    return precision;
  }
}
