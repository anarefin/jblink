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

  /** AM-6: Blnk's float64 input limit. */
  public static final int MAX_SIGNIFICANT_DIGITS = 15;

  private Money() {}

  /** AM-2: a missing or 0 precision means 1. */
  public static long normalizePrecision(long precision) {
    return precision == 0 ? 1 : precision;
  }

  /**
   * AM-4 and AM-8: {@code round_half_away_from_zero(amount × precision)} ({@code model.go:429}).
   */
  public static BigInteger preciseAmount(BigDecimal amount, long precision) {
    return amount
        .multiply(BigDecimal.valueOf(positive(precision)))
        .setScale(0, RoundingMode.HALF_UP)
        .toBigIntegerExact();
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
   * AM-6, as Blnk counts them ({@code api/model/model.go:312}): the digits of the plain decimal
   * without its point and leading zeros, so an integer's trailing zeros count.
   */
  public static int significantDigits(BigDecimal amount) {
    String digits = plain(amount.abs()).replace(".", "");
    int start = 0;
    while (start < digits.length() && digits.charAt(start) == '0') {
      start++;
    }
    return digits.length() - start;
  }

  private static long positive(long precision) {
    if (precision < 1) {
      throw new IllegalArgumentException("precision must be a positive integer: " + precision);
    }
    return precision;
  }
}
