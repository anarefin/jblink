package com.jblink.ledger.service.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import com.jblink.ledger.service.model.MatchingCriterion;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * Rule evaluation (08 §5.2). Ports Jblink {@code reconciliation_test.go} {@code TestMatchingRules}
 * and the matcher cases of {@code reconciliation_matching_test.go}. Amount drift is relative to the
 * external amount ({@code |ext − int| ≤ drift × |ext|}, ticket 36), so the Jblink boundary rows
 * that scaled by the internal amount are restated against the external one.
 */
class ReconciliationMatcherTest {

  static final Instant BASE = Instant.parse("2026-01-15T12:00:00Z");

  // --- TestMatchingRules ---

  final ReconItem external =
      ReconItem.single("ext1", dec("100"), BASE, "USD", "Test transaction", "REF123");
  final ReconItem internal =
      ReconItem.single(
          "int1",
          dec("101"),
          BASE.plus(Duration.ofHours(1)),
          "USD",
          "Internal test transaction",
          "INT-REF123");

  @Test
  void amountMatchingWithDrift() {
    assertThat(matches(rule(c("amount", "equals", "0.01")))).isTrue();
    assertThat(matches(rule(c("amount", "equals", "0")))).isFalse();
  }

  @Test
  void dateMatchingWithDrift() {
    assertThat(matches(rule(c("date", "equals", "3600")))).isTrue();
  }

  @Test
  void descriptionAndReferencePartialMatching() {
    assertThat(matches(rule(c("description", "contains", null)))).isTrue();
    assertThat(matches(rule(c("reference", "contains", null)))).isTrue();
  }

  @Test
  void currencyExactMatching() {
    assertThat(matches(rule(c("currency", "equals", null)))).isTrue();
  }

  @Test
  void multipleCriteriaMatching() {
    assertThat(matches(rule(c("amount", "equals", "0.01"), c("currency", "equals", null))))
        .isTrue();
  }

  @Test
  void nonMatchingRule() {
    assertThat(matches(rule(c("amount", "equals", "0"), c("description", "equals", null))))
        .isFalse();
  }

  // --- TestRecon_MatchesGroupAmount_EqualsBoundaries (drift × |ext|) ---

  @ParameterizedTest(name = "{0}")
  @CsvSource({
    "exact match zero drift, 100, 100, 0, true",
    "one cent over zero drift, 100.01, 100, 0, false",
    "one cent under zero drift, 99.99, 100, 0, false",
    "exactly at upper drift boundary, 100, 150, 0.5, true",
    "exactly at lower drift boundary, 100, 50, 0.5, true",
    "just past upper drift boundary, 100, 150.0001, 0.5, false",
    "just past lower drift boundary, 100, 49.9999, 0.5, false",
    "boundary with quarter drift, 200, 250, 0.25, true",
    "just past quarter drift, 200, 250.001, 0.25, false",
    "zero amounts zero drift, 0, 0, 0, true",
    "zero external amount kills all drift, 0, 5, 0.5, false",
    "negative amounts identical, -100, -100, 0.01, true",
    "negative amounts within drift, -100, -100.5, 0.01, true",
    "negative amounts past drift, -100, -150, 0.01, false",
  })
  void amountEqualsBoundaries(String name, String ext, String in, String drift, boolean expected) {
    assertThat(amount(ext, in, c("amount", "equals", drift))).isEqualTo(expected);
  }

  @Test
  void amountGreaterAndLessThanAreStrictAndContainsNeverMatches() {
    assertThat(amount("100.01", "100", c("amount", "greater_than", null))).isTrue();
    assertThat(amount("100", "100", c("amount", "greater_than", null))).isFalse();
    assertThat(amount("99.99", "100", c("amount", "less_than", null))).isTrue();
    assertThat(amount("100", "100", c("amount", "less_than", null))).isFalse();
    assertThat(amount("100", "100", c("amount", "contains", null))).isFalse();
  }

  // --- TestRecon_MatchesGroupDate_* ---

  @ParameterizedTest(name = "{0}")
  @CsvSource({
    "same instant zero drift, 0, 0, true",
    "one second late zero drift, 1000, 0, false",
    "one second early zero drift, -1000, 0, false",
    "exactly at +drift, 60000, 60, true",
    "exactly at -drift, -60000, 60, true",
    "one second past +drift, 61000, 60, false",
    "one second past -drift, -61000, 60, false",
    "60.9s against 60s drift, 60900, 60, false",
    "0.99s against exact rule, 990, 0, false",
    "fractional drift covers it, 1500, 1.5, true",
  })
  void dateEqualsBoundaries(String name, long offsetMillis, String drift, boolean expected) {
    ReconItem ext = item("e", "1", BASE.plusMillis(offsetMillis), "USD", "", "");
    ReconItem in = item("i", "1", BASE, "USD", "", "");
    assertThat(ReconciliationMatcher.matches(ext, in, rule(c("date", "equals", drift))))
        .isEqualTo(expected);
  }

  @Test
  void dateGreaterAndLessThanCompareTheExternalDateStrictly() {
    ReconItem in = item("i", "1", BASE, "USD", "", "");
    ReconItem later = item("e", "1", BASE.plusNanos(1), "USD", "", "");
    ReconItem same = item("e", "1", BASE, "USD", "", "");
    assertThat(ReconciliationMatcher.matches(later, in, rule(c("date", "greater_than", null))))
        .isTrue();
    assertThat(ReconciliationMatcher.matches(same, in, rule(c("date", "greater_than", null))))
        .isFalse();
    assertThat(ReconciliationMatcher.matches(in, later, rule(c("date", "less_than", null))))
        .isTrue();
  }

  // --- TestRecon_MatchesString_* / MatchesCurrency ---

  @Test
  void stringEqualsIsCaseInsensitiveAndMatchesAnyGroupPart() {
    assertThat(ref("REF-1", "REF-1", "equals", null)).isTrue();
    assertThat(ref("ref-1", "REF-1", "equals", null)).isTrue();
    assertThat(ref("REF-1", "REF-2", "equals", null)).isFalse();
    assertThat(ref("REF", "REF-1", "equals", null)).isFalse();
    assertThat(ref("REF-1", "REF-1", "greater_than", null)).isFalse();

    ReconItem group =
        ReconItem.group(
            List.of(
                item("a", "1", BASE, "USD", "", "REF1-A"),
                item("b", "1", BASE, "USD", "", "REF1-B")));
    ReconItem ext = item("e", "2", BASE, "USD", "", "ref1-b");
    assertThat(ReconciliationMatcher.matches(ext, group, rule(c("reference", "equals", null))))
        .isTrue();
  }

  @Test
  void containsUsesContainmentThenLevenshteinSimilarity() {
    assertThat(ref("INV-123", "payment inv-123 settled", "contains", "0")).isTrue();
    assertThat(ref("Payment INV-123 settled", "inv-123", "contains", "0")).isTrue();
    // distance 2, length 13: 15% allows 1, 16% allows 2.
    assertThat(ref("payment-12345", "payment-12399", "contains", "15")).isFalse();
    assertThat(ref("payment-12345", "payment-12399", "contains", "16")).isTrue();
    assertThat(ref("abc", "xyz", "contains", "100")).isTrue();
    assertThat(ref("abc", "xyz", "contains", null)).isFalse();
  }

  @Test
  void currencyIsCaseInsensitiveAndAMixedGroupPasses() {
    assertThat(currency("usd", "USD")).isTrue();
    assertThat(currency("USD", "EUR")).isFalse();
    ReconItem mixed =
        ReconItem.group(
            List.of(item("a", "1", BASE, "USD", "", ""), item("b", "1", BASE, "EUR", "", "")));
    assertThat(mixed.currency()).isEqualTo("MIXED");
    ReconItem ext = item("e", "2", BASE, "GBP", "", "");
    assertThat(ReconciliationMatcher.matches(ext, mixed, rule(c("currency", "equals", null))))
        .isTrue();
  }

  // Review finding: 64 KB statement fields must not make `contains` quadratic.
  @Test
  void containsOnLargeFieldsStaysFast() {
    String a = "a".repeat(65_536) + "x";
    String b = "b".repeat(65_536) + "y";
    String near = "payment-12345" + "z".repeat(60_000);
    assertTimeoutPreemptively(
        Duration.ofSeconds(2),
        () -> {
          for (int i = 0; i < 200; i++) {
            assertThat(ref(a, b, "contains", "100")).isTrue(); // capped text, full drift
            assertThat(ref(a, b, "contains", "50")).isFalse();
            assertThat(ref(near, "payment-12399", "contains", "16")).isFalse();
          }
        });
  }

  @Test
  void levenshteinBandMatchesTheFullDistanceWithinTheBound() {
    int[] x = "kitten".codePoints().toArray();
    int[] y = "sitting".codePoints().toArray();
    assertThat(ReconciliationMatcher.boundedLevenshtein(x, y, 3)).isEqualTo(3);
    assertThat(ReconciliationMatcher.boundedLevenshtein(x, y, 2)).isGreaterThan(2);
    assertThat(ReconciliationMatcher.boundedLevenshtein(x, x, 0)).isZero();
    assertThat(ReconciliationMatcher.boundedLevenshtein(new int[0], y, 7)).isEqualTo(7);
  }

  // --- TestRecon_MatchesRules_EdgeCases ---

  @Test
  void ruleSetEdgeCases() {
    ReconItem ext = item("e", "100", BASE, "USD", "salary", "REF-1");
    ReconItem in = item("i", "100", BASE, "USD", "salary", "REF-1");
    ReconItem otherRef = item("i", "100", BASE, "USD", "salary", "OTHER");

    assertThat(ReconciliationMatcher.matches(ext, in, List.of())).isFalse();
    assertThat(ReconciliationMatcher.matches(ext, in, rule(c("narration", "equals", null))))
        .isFalse();

    List<List<MatchingCriterion>> all =
        rule(
            c("amount", "equals", "0"),
            c("currency", "equals", null),
            c("reference", "equals", null),
            c("date", "equals", "0"),
            c("description", "equals", null));
    assertThat(ReconciliationMatcher.matches(ext, in, all)).isTrue();
    assertThat(ReconciliationMatcher.matches(ext, otherRef, all)).isFalse();

    List<List<MatchingCriterion>> any =
        List.of(List.of(c("reference", "equals", null)), List.of(c("amount", "equals", "0")));
    assertThat(ReconciliationMatcher.matches(ext, otherRef, any)).isTrue();
  }

  // --- TestRecon_MatchesGroup_SumAndEarliestDate ---

  @Test
  void aGroupSumsAmountsTakesTheEarliestDateAndJoinsTexts() {
    ReconItem group =
        ReconItem.group(
            List.of(
                item("int_1", "100.25", BASE.plus(Duration.ofHours(2)), "USD", "Part A", "RA"),
                item("int_2", "199.75", BASE, "USD", "Part B", "RB")));
    assertThat(group.amount()).isEqualByComparingTo("300");
    assertThat(group.date()).isEqualTo(BASE);
    assertThat(group.currency()).isEqualTo("USD");
    assertThat(group.descriptions()).containsExactly("Part A", "Part B");
    assertThat(group.memberIds()).containsExactly("int_1", "int_2");

    ReconItem ext = item("e", "300", BASE, "USD", "part b", "");
    assertThat(
            ReconciliationMatcher.matches(
                ext,
                group,
                rule(
                    c("amount", "equals", "0"),
                    c("date", "equals", "0"),
                    c("description", "equals", null))))
        .isTrue();
  }

  // --- TestRecon_CalculateMatchingBounds ---

  @Test
  void boundsWidenAcrossRulesAndAreDroppedWhenARuleHasNoSuchCriterion() {
    ReconItem ext = item("e", "100", BASE, "USD", "", "");
    MatchingBounds bounds =
        MatchingBounds.of(
            ext,
            List.of(
                List.of(c("amount", "equals", "0.01"), c("date", "equals", "60")),
                List.of(c("amount", "equals", "0.1"), c("date", "equals", "3600"))));
    assertThat(bounds.minAmount()).isEqualByComparingTo("90");
    assertThat(bounds.maxAmount()).isEqualByComparingTo("110");
    assertThat(bounds.minDate()).isEqualTo(BASE.minusSeconds(3600));
    assertThat(bounds.maxDate()).isEqualTo(BASE.plusSeconds(3600));
    assertThat(bounds.currency()).isEqualTo("USD");

    MatchingBounds loose =
        MatchingBounds.of(
            ext,
            List.of(
                List.of(c("amount", "equals", "0.01")), List.of(c("reference", "equals", null))));
    assertThat(loose.minAmount()).isNull();
    assertThat(loose.maxAmount()).isNull();
    assertThat(loose.minDate()).isNull();

    MatchingBounds negative =
        MatchingBounds.of(
            item("e", "-100", BASE, "", "", ""), List.of(List.of(c("amount", "equals", "0.5"))));
    assertThat(negative.minAmount()).isEqualByComparingTo("-150");
    assertThat(negative.maxAmount()).isEqualByComparingTo("-50");
    assertThat(negative.currency()).isNull();
  }

  // --- helpers ---

  boolean matches(List<List<MatchingCriterion>> rules) {
    return ReconciliationMatcher.matches(external, internal, rules);
  }

  static boolean amount(String ext, String in, MatchingCriterion criterion) {
    return ReconciliationMatcher.matches(
        item("e", ext, BASE, "USD", "", ""), item("i", in, BASE, "USD", "", ""), rule(criterion));
  }

  static boolean ref(String ext, String in, String operator, @Nullable String drift) {
    return ReconciliationMatcher.matches(
        item("e", "1", BASE, "USD", "", ext),
        item("i", "1", BASE, "USD", "", in),
        rule(c("reference", operator, drift)));
  }

  static boolean currency(String ext, String in) {
    return ReconciliationMatcher.matches(
        item("e", "1", BASE, ext, "", ""),
        item("i", "1", BASE, in, "", ""),
        rule(c("currency", "equals", null)));
  }

  static ReconItem item(
      String id, String amount, Instant date, String currency, String description, String ref) {
    return ReconItem.single(id, dec(amount), date, currency, description, ref);
  }

  static List<List<MatchingCriterion>> rule(MatchingCriterion... criteria) {
    return List.of(List.of(criteria));
  }

  static MatchingCriterion c(String field, String operator, @Nullable String drift) {
    return new MatchingCriterion(field, operator, null, null, drift == null ? null : dec(drift));
  }

  static BigDecimal dec(String s) {
    return new BigDecimal(s);
  }
}
