package com.jblink.ledger.common.util;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.math.BigInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * AM-1, AM-4..AM-6 and AM-8. Ports the conversion cases of Blnk {@code model/model_test.go} ({@code
 * TestApplyPrecision}, {@code TestApplyPrecisionWithEmptyAmount}) and {@code
 * model/precision_edge_test.go} ({@code TestApplyPrecision_EdgeCases}); expected values are Blnk's.
 */
class MoneyTest {

  // TestApplyPrecision; TestApplyPrecision_EdgeCases "float-hostile decimal amounts convert
  // exactly"
  @ParameterizedTest
  @CsvSource({
    "123.45, 100, 12345",
    "19.99, 100, 1999",
    "0.1, 100000000, 10000000",
    "0.29, 100, 29",
    "1.13, 100, 113",
    "4.35, 100, 435",
    "123456789.99, 100, 12345678999",
    "10, 100, 1000",
    "42, 1, 42",
  })
  void anAmountConvertsExactlyToMinorUnits(String amount, long precision, String expected) {
    assertThat(Money.preciseAmount(new BigDecimal(amount), precision))
        .isEqualTo(new BigInteger(expected));
  }

  // AM-4: "amount finer than precision must not silently corrupt" (Blnk rounds half away from 0).
  @ParameterizedTest
  @CsvSource({"1.005, 100, 101", "1.004, 100, 100", "0.5, 1, 1", "2.5, 1, 3", "1.235, 100, 124"})
  void aFinerAmountRoundsHalfAwayFromZero(String amount, long precision, String expected) {
    assertThat(Money.preciseAmount(new BigDecimal(amount), precision))
        .isEqualTo(new BigInteger(expected));
  }

  // AM-2: "zero precision defaults to 1".
  @Test
  void aMissingOrZeroPrecisionMeansOne() {
    assertThat(Money.normalizePrecision(0)).isEqualTo(1);
    assertThat(Money.normalizePrecision(100)).isEqualTo(100);
    assertThat(Money.preciseAmount(new BigDecimal("42"), Money.normalizePrecision(0)))
        .isEqualTo(BigInteger.valueOf(42));
  }

  // AM-5: "existing positive precise amount drives the decimal amount", "amount-only conversion
  // fills AmountString", "zero precise amount fills AmountString".
  @ParameterizedTest
  @CsvSource({
    "1001, 100, 10.01",
    "1000, 100, 10",
    "0, 100, 0",
    "10050, 100, 100.5",
    "922337203684775808, 10000000000, 92233720.3684775808",
    "1, 3, 0.3333333333333333333333333333333333",
  })
  void theDecimalAmountIsExactAndPlain(String precise, long precision, String expected) {
    assertThat(Money.amountString(new BigInteger(precise), precision)).isEqualTo(expected);
  }

  // "round trip precise->decimal->precise is lossless" (beyond float64).
  @Test
  void aRoundTripThroughTheDecimalAmountIsLossless() {
    BigInteger original = new BigInteger("999999999999999999");
    BigDecimal amount = Money.amount(original, 100);
    assertThat(amount.toPlainString()).isEqualTo("9999999999999999.99");
    assertThat(Money.preciseAmount(amount, 100)).isEqualTo(original);
  }

  // AM-6: Blnk counts the digits of the plain decimal, integer trailing zeros included.
  @ParameterizedTest
  @CsvSource({
    "123456789012345, 15",
    "1234567890123456, 16",
    "1000000000000000, 16",
    "0.000123, 3",
    "100.50, 4",
    "12345678.1234567, 15",
  })
  void significantDigitsFollowBlnk(String amount, int digits) {
    assertThat(Money.significantDigits(new BigDecimal(amount))).isEqualTo(digits);
  }

  // AM-8, TestCanProcessTransaction_OverdraftBoundary "float-hostile overdraft limit".
  @Test
  void anOverdraftLimitConvertsLikeAnAmount() {
    assertThat(Money.preciseAmount(new BigDecimal("0.29"), 100)).isEqualTo(BigInteger.valueOf(29));
    assertThat(Money.preciseAmount(new BigDecimal("10.0"), 100))
        .isEqualTo(BigInteger.valueOf(1000));
  }

  // The hash input (model.go:69): Go FormatFloat(amount, 'f', -1), the shortest plain decimal.
  @ParameterizedTest
  @CsvSource({"100.50, 100.5", "100, 100", "100.00, 100", "1E+2, 100", "0.000001, 0.000001"})
  void thePlainAmountMatchesGoFormatFloat(String amount, String expected) {
    assertThat(Money.plain(new BigDecimal(amount))).isEqualTo(expected);
  }

  @Test
  void precisionMustBePositive() {
    assertThatThrownBy(() -> Money.preciseAmount(BigDecimal.ONE, 0))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> Money.amount(BigInteger.ONE, -1))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
