package com.jblink.ledger.service.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.ValidationException;
import com.jblink.ledger.service.domain.SplitAllocation.Leg;
import com.jblink.ledger.service.domain.SplitAllocation.Share;
import java.math.BigInteger;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * 03 §5. Ports Jblink {@code model/transaction_test.go TestCalculateDistributionsPrecise}, {@code
 * TestSplitTransactionPrecise}, {@code transaction_split_attribution_test.go} and the split cases
 * of {@code mutation_killers_test.go}. Expected values are Jblink's literals in minor units.
 */
class SplitAllocationTest {

  private static Share d(String identifier, String distribution) {
    return new Share(identifier, distribution, "");
  }

  private static BigInteger n(long v) {
    return BigInteger.valueOf(v);
  }

  private static Map<String, BigInteger> minor(Object... pairs) {
    Map<String, BigInteger> m = new LinkedHashMap<>();
    for (int i = 0; i < pairs.length; i += 2) {
      m.put((String) pairs[i], n(((Number) pairs[i + 1]).longValue()));
    }
    return m;
  }

  static Stream<Arguments> jblinkCases() {
    return Stream.of(
        Arguments.of(
            "Fixed and Percentage",
            100000L,
            100L,
            List.of(d("A", "200"), d("B", "50%"), d("C", "left")),
            minor("A", 20000, "B", 50000, "C", 30000)),
        Arguments.of(
            "Ride Fee Distribution",
            150L,
            100L,
            List.of(d("@TaxiPay_REV", "50%"), d("@B_REV", "45%"), d("@Assoc_REV", "left")),
            minor("@TaxiPay_REV", 76, "@B_REV", 67, "@Assoc_REV", 7)),
        Arguments.of(
            "Multiple Fixed Amounts",
            100000L,
            100L,
            List.of(d("A", "200"), d("B", "300"), d("C", "left")),
            minor("A", 20000, "B", 30000, "C", 50000)),
        Arguments.of(
            "Rounding Edge Case",
            10001L,
            100L,
            List.of(d("A", "33.33%"), d("B", "33.33%"), d("C", "33.34%")),
            minor("A", 3333, "B", 3333, "C", 3335)),
        Arguments.of(
            "Small Amount Distribution",
            1L,
            100L,
            List.of(d("A", "50%"), d("B", "50%")),
            minor("A", 1, "B", 0)),
        Arguments.of(
            "Complex Mixed Distribution",
            123456L,
            100L,
            List.of(d("A", "500"), d("B", "25%"), d("C", "10%"), d("D", "left")),
            minor("A", 50001, "B", 30864, "C", 12345, "D", 30246)),
        Arguments.of(
            "Crypto Distribution with High Precision",
            3000000L,
            1000000L,
            List.of(d("@Dest1", "left"), d("@Dest2", "4.300000%")),
            minor("@Dest1", 2871000, "@Dest2", 129000)));
  }

  // TestCalculateDistributionsPrecise (all cases).
  @ParameterizedTest(name = "{0}")
  @MethodSource("jblinkCases")
  void jblinksDistributionCasesGiveJblinksAmounts(
      String name, long total, long precision, List<Share> shares, Map<String, BigInteger> want) {
    assertThat(SplitAllocation.distribute(n(total), shares, precision))
        .containsExactlyInAnyOrderEntriesOf(want);
  }

  // TestSplitTransactionPrecise: one leg per source, in order, with Jblink's amounts.
  @Test
  void aSplitGivesOneLegPerIdentifierInRequestOrder() {
    assertThat(
            SplitAllocation.legs(
                n(100000), List.of(d("A", "200"), d("B", "50%"), d("C", "left")), 100))
        .containsExactly(new Leg("A", n(20000)), new Leg("B", n(50000)), new Leg("C", n(30000)));
  }

  // TestSplitTransactionPrecise_PreservesInputOrder, _ReferencesAreStable.
  @Test
  void legsKeepTheCallersOrderOnEveryRun() {
    for (int i = 0; i < 50; i++) {
      assertThat(
              SplitAllocation.legs(
                  n(10000), List.of(d("bln_A", "50%"), d("bln_B", "30%"), d("bln_C", "20%")), 100))
          .extracting(Leg::identifier)
          .containsExactly("bln_A", "bln_B", "bln_C");
    }
  }

  // TestSplitTransactionPrecise_RepeatedIdentifierEmitsOneLeg.
  @Test
  void aRepeatedIdentifierEmitsOneLegWithTheMergedAmount() {
    assertThat(SplitAllocation.legs(n(10000), List.of(d("bln_A", "60"), d("bln_A", "40")), 100))
        .containsExactly(new Leg("bln_A", n(10000)));
  }

  // TestSplit_ExactlyHundredPercentAllowed.
  @Test
  void exactlyOneHundredPercentIsAllowed() {
    assertThat(SplitAllocation.legs(n(10000), List.of(d("a", "60%"), d("b", "40%")), 100))
        .containsExactly(new Leg("a", n(6000)), new Leg("b", n(4000)));
  }

  // TestSplit_FixedAmountEqualToRemainingAllowed.
  @Test
  void aFixedAmountEqualToTheTotalIsAllowed() {
    assertThat(SplitAllocation.legs(n(10000), List.of(d("a", "100")), 100))
        .containsExactly(new Leg("a", n(10000)));
  }

  @Test
  void aZeroTotalGivesEveryIdentifierZero() {
    assertThat(SplitAllocation.distribute(BigInteger.ZERO, List.of(d("a", "10"), d("b", "x")), 100))
        .containsExactlyInAnyOrderEntriesOf(minor("a", 0, "b", 0));
  }

  @Test
  void preciseDistributionIsAFixedAmountInMinorUnits() {
    assertThat(
            SplitAllocation.legs(
                n(10000), List.of(new Share("a", "", "1006"), new Share("b", "", "left")), 100))
        .containsExactly(new Leg("a", n(1006)), new Leg("b", n(8994)));
  }

  @Test
  void aPercentageShareBelowOneMinorUnitBecomesZeroAndItsGapGoesToTheLargestShare() {
    // 1% of 50 = 0.5 -> 0; target 50 * 100% = 50, so the 0.5 gap lands on the 99% share.
    assertThat(SplitAllocation.legs(n(50), List.of(d("a", "99%"), d("b", "1%")), 1))
        .containsExactly(new Leg("a", n(50)), new Leg("b", n(0)));
  }

  // 03 §5 tie-breaking: equal largest shares, the first in request order takes the difference.
  @Test
  void tiesForLargestGoToTheFirstInRequestOrder() {
    assertThat(SplitAllocation.legs(n(101), List.of(d("x", "50%"), d("y", "50%")), 1))
        .containsExactly(new Leg("x", n(51)), new Leg("y", n(50)));
    assertThat(SplitAllocation.legs(n(101), List.of(d("y", "50%"), d("x", "50%")), 1))
        .containsExactly(new Leg("y", n(51)), new Leg("x", n(50)));
  }

  @Test
  void aZeroFixedAmountGivesNoLeg() {
    assertThat(SplitAllocation.legs(n(100), List.of(d("a", "0"), d("b", "left")), 1))
        .containsExactly(new Leg("b", n(100)));
  }

  static Stream<Arguments> invalid() {
    return Stream.of(
        Arguments.of("negative fixed", List.of(d("a", "-50"), d("b", "left"))),
        Arguments.of("negative percent", List.of(d("a", "150%"), d("b", "-50%"))),
        Arguments.of("negative precise", List.of(new Share("a", "", "-5"), d("b", "left"))),
        Arguments.of("over 100 percent", List.of(d("a", "60%"), d("b", "50%"))),
        Arguments.of("fixed over the total", List.of(d("a", "150"))),
        Arguments.of("fixed over the remainder", List.of(d("a", "60"), d("b", "50"))),
        Arguments.of("two lefts", List.of(d("a", "left"), d("b", "left"))),
        Arguments.of("left on a fixed identifier", List.of(d("a", "10"), d("a", "left"))),
        Arguments.of(
            "fixed and percent over the total",
            List.of(d("a", "60"), d("b", "50%"), d("c", "left"))),
        Arguments.of("only zero shares", List.of(d("a", "0%"), d("b", "0"))),
        Arguments.of("bad fixed", List.of(d("a", "ten"))),
        Arguments.of("bad percent", List.of(d("a", "x%"))),
        Arguments.of("bad precise", List.of(new Share("a", "", "1.5"))),
        Arguments.of("huge exponent", List.of(d("a", "1e999999999"))));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("invalid")
  void anInvalidDistributionIsRefused(String name, List<Share> shares) {
    assertThatThrownBy(() -> SplitAllocation.legs(n(10000), shares, 100))
        .isInstanceOfSatisfying(
            ValidationException.class,
            e -> assertThat(e.code()).isEqualTo(ErrorCode.TXN_INVALID_DISTRIBUTION));
  }

  @Test
  void jblinksMessagesAreKept() {
    assertThatThrownBy(
            () -> SplitAllocation.legs(n(10000), List.of(d("a", "60%"), d("b", "50%")), 100))
        .hasMessage("total distributions exceed 100% or total amount");
    assertThatThrownBy(
            () -> SplitAllocation.legs(n(10000), List.of(d("a", "left"), d("b", "left")), 100))
        .hasMessage("multiple identifiers with 'left' distribution");
    assertThatThrownBy(() -> SplitAllocation.legs(n(10000), List.of(d("a", "-1")), 100))
        .hasMessage("distribution cannot be negative");
  }
}
