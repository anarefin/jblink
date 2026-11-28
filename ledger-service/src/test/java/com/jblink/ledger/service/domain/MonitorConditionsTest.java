package com.jblink.ledger.service.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.math.BigInteger;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * 08 §3, 01 §3.5: conditions compare {@code balance.<field>} with {@code precise_value} as exact
 * integers; {@code precise_value = round_half_up(value × precision)} (AM-8). Ports Jblink's {@code
 * TestCheckCondition*} and {@code MonitorPreciseValue} cases.
 */
class MonitorConditionsTest {

  // balance=1000, credit=1500, debit=500, inflight=-30, inflight_credit=20, inflight_debit=50
  static final BalanceSnapshot SNAPSHOT =
      new BalanceSnapshot(
          "bln_1",
          7,
          BigInteger.valueOf(1000),
          BigInteger.valueOf(1500),
          BigInteger.valueOf(500),
          BigInteger.valueOf(-30),
          BigInteger.valueOf(20),
          BigInteger.valueOf(50));

  @ParameterizedTest(name = "{0} {1} {2} -> {3}")
  @CsvSource({
    "balance, >, 999, true",
    "balance, >, 1000, false",
    "balance, <, 1001, true",
    "balance, <, 1000, false",
    "balance, >=, 1000, true",
    "balance, >=, 1001, false",
    "balance, <=, 1000, true",
    "balance, <=, 999, false",
    "balance, =, 1000, true",
    "balance, =, 1001, false",
    "balance, !=, 1001, true",
    "balance, !=, 1000, false",
    "credit_balance, =, 1500, true",
    "debit_balance, =, 500, true",
    "inflight_balance, <, 0, true",
    "inflight_balance, =, -30, true",
    "inflight_credit_balance, =, 20, true",
    "inflight_debit_balance, >, 49, true",
    "inflight_debit_balance, >, 50, false"
  })
  void everyOperatorComparesTheFieldWithThePreciseValue(
      String field, String operator, long threshold, boolean expected) {
    assertThat(MonitorConditions.holds(field, operator, BigInteger.valueOf(threshold), SNAPSHOT))
        .isEqualTo(expected);
  }

  // Comparisons stay exact beyond the range of a long or a double.
  @ParameterizedTest
  @CsvSource({
    "123456789012345678901234567890, =, true",
    "123456789012345678901234567891, <, true",
    "123456789012345678901234567889, >, true",
    "123456789012345678901234567891, =, false"
  })
  void comparisonsAreExactOnHugeIntegers(String threshold, String operator, boolean expected) {
    BigInteger huge = new BigInteger("123456789012345678901234567890");
    BalanceSnapshot s =
        new BalanceSnapshot(
            "bln_h",
            2,
            huge,
            huge,
            BigInteger.ZERO,
            BigInteger.ZERO,
            BigInteger.ZERO,
            BigInteger.ZERO);
    assertThat(MonitorConditions.holds("balance", operator, new BigInteger(threshold), s))
        .isEqualTo(expected);
  }

  @ParameterizedTest(name = "{0} x {1} = {2}")
  @CsvSource({
    "1000.00, 100, 100000",
    "0.29, 100, 29",
    "1.005, 100, 101",
    "1.004, 100, 100",
    "-1.005, 100, -101",
    "500, 1, 500",
    "500, 0, 500",
    "0, 100, 0",
    "12.3456, 1000, 12346"
  })
  void thePreciseValueRoundsHalfUp(String value, long precision, String expected) {
    assertThat(MonitorConditions.preciseValue(new BigDecimal(value), precision))
        .isEqualTo(new BigInteger(expected));
  }

  @ParameterizedTest
  @CsvSource({"balance, true", "debit_balance, true", "amount, false", "Balance, false"})
  void onlyTheSixBalanceFieldsAreValid(String field, boolean valid) {
    assertThat(MonitorConditions.isField(field)).isEqualTo(valid);
  }

  @ParameterizedTest
  @CsvSource({">, true", "<, true", ">=, true", "<=, true", "=, true", "!=, true", "==, false"})
  void onlyTheSixOperatorsAreValid(String operator, boolean valid) {
    assertThat(MonitorConditions.isOperator(operator)).isEqualTo(valid);
  }

  @ParameterizedTest
  @CsvSource(
      value = {"'', edge", "edge, edge", "level, level"},
      emptyValue = "")
  void aMissingTriggerIsEdge(String sent, String expected) {
    assertThat(MonitorConditions.trigger(sent.isEmpty() ? null : sent)).isEqualTo(expected);
  }

  @ParameterizedTest
  @CsvSource({"EDGE", "always", "' '"})
  void anyOtherTriggerIsRefused(String sent) {
    assertThatThrownBy(() -> MonitorConditions.trigger(sent))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("trigger must be either \"edge\" or \"level\"");
  }

  @ParameterizedTest
  @CsvSource({"nope, >", "balance, =="})
  void anUnknownFieldOrOperatorNeverHolds(String field, String operator) {
    assertThatThrownBy(() -> MonitorConditions.holds(field, operator, BigInteger.ONE, SNAPSHOT))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
