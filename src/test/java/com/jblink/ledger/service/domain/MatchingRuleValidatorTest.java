package com.jblink.ledger.service.domain;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.ValidationException;
import com.jblink.ledger.service.model.MatchingCriterion;
import com.jblink.ledger.service.model.NewMatchingRule;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Ports Jblink {@code reconciliation_rules_test.go} (validateRule and friends; 08 §5.2). */
class MatchingRuleValidatorTest {

  static final String AMOUNT_DRIFT =
      "drift for amount must be between 0 and 1 (fraction, e.g. 0.01 = 1%)";
  static final String DATE_DRIFT = "drift for date must be non-negative (seconds)";
  static final String CONTAINS_DRIFT =
      "drift for contains must be between 0 and 100 (similarity percentage)";

  // TestRecon_ValidateRuleBasics
  @Test
  void anEmptyNameIsRefused() {
    assertInvalid(rule("", List.of(c("amount", "equals", null))), "rule name is required");
    assertInvalid(rule("  ", List.of(c("amount", "equals", null))), "rule name is required");
  }

  @Test
  void noCriteriaIsRefused() {
    assertInvalid(rule("r", List.of()), "at least one matching criteria is required");
  }

  @Test
  void aValidRuleIsAccepted() {
    assertThatCode(
            () -> MatchingRuleValidator.validate(rule("r", List.of(c("amount", "equals", null)))))
        .doesNotThrowAnyException();
  }

  // TestRecon_ValidateOperator
  @ParameterizedTest
  @ValueSource(
      strings = {"", "EQUALS", "Equals", "after", "before", "regex", "not_equals", " equals"})
  void unknownOperatorsAreRefused(String op) {
    assertInvalid(
        rule("r", List.of(c("amount", op, null))),
        op.isEmpty() ? "field and operator are required for each criteria" : "invalid operator");
  }

  // TestRecon_ValidateField
  @ParameterizedTest
  @ValueSource(strings = {"Amount", "AMOUNT", "narration", "id", "source", " amount"})
  void unknownFieldsAreRefused(String field) {
    assertInvalid(rule("r", List.of(c(field, "equals", null))), "invalid field");
  }

  // TestRecon_ValidateCriteria: missing field / operator
  @Test
  void aCriterionNeedsFieldAndOperator() {
    assertInvalid(
        rule("r", List.of(c("", "equals", null))),
        "field and operator are required for each criteria");
    assertInvalid(
        rule("r", List.of(c("amount", "", null))),
        "field and operator are required for each criteria");
  }

  // TestRecon_ValidateCriteria: every valid field x operator combination passes
  @Test
  void everyFieldAndOperatorCombinationIsAcceptedWithoutDrift() {
    for (String f : List.of("amount", "date", "description", "reference", "currency")) {
      for (String op : List.of("equals", "greater_than", "less_than", "contains")) {
        assertThatCode(() -> MatchingRuleValidator.validate(rule("r", List.of(c(f, op, null)))))
            .as("%s %s", f, op)
            .doesNotThrowAnyException();
      }
    }
  }

  // TestRecon_ValidateDrift
  @ParameterizedTest
  @CsvSource({
    "amount, equals, 0, ",
    "amount, equals, 1, ",
    "amount, equals, 0.5, ",
    "amount, equals, -0.000001, AMOUNT",
    "amount, equals, 1.000001, AMOUNT",
    "amount, equals, -1, AMOUNT",
    "amount, equals, 101, AMOUNT",
    "date, equals, 0, ",
    "date, equals, 31536000, ",
    "date, equals, -0.000001, DATE",
    "date, equals, -1, DATE",
    "amount, greater_than, -50, ",
    "description, equals, 1000, ",
    "currency, equals, -5, ",
    "description, contains, 0, ",
    "description, contains, 100, ",
    "description, contains, 80.5, ",
    "description, contains, 100.01, CONTAINS",
    "reference, contains, -1, CONTAINS",
    "amount, contains, 1000, CONTAINS",
  })
  void driftIsCheckedForTheFieldAndOperator(
      String field, String op, String drift, @Nullable String error) {
    NewMatchingRule rule = rule("r", List.of(c(field, op, new BigDecimal(drift))));
    if (error == null) {
      assertThatCode(() -> MatchingRuleValidator.validate(rule)).doesNotThrowAnyException();
    } else {
      assertInvalid(
          rule,
          switch (error) {
            case "AMOUNT" -> AMOUNT_DRIFT;
            case "DATE" -> DATE_DRIFT;
            default -> CONTAINS_DRIFT;
          });
    }
  }

  // AM-6: a drift travels as an exact decimal and must stay small enough to print.
  @ParameterizedTest
  @ValueSource(strings = {"1e999999999", "1e-999999999", "1e16", "0.0000000000000000001"})
  void anUnprintableDriftIsRefused(String drift) {
    assertInvalid(
        rule("r", List.of(c("description", "equals", new BigDecimal(drift)))),
        "allowable_drift is out of range");
  }

  // TestRecon_ValidateRule: second criterion invalid fails whole rule
  @Test
  void anInvalidSecondCriterionFailsTheRule() {
    List<MatchingCriterion> criteria = new ArrayList<>();
    criteria.add(c("amount", "equals", new BigDecimal("0.01")));
    criteria.add(c("date", "equals", new BigDecimal(-1)));
    assertInvalid(rule("r", criteria), DATE_DRIFT);
  }

  private static void assertInvalid(NewMatchingRule rule, String message) {
    assertThatThrownBy(() -> MatchingRuleValidator.validate(rule))
        .isInstanceOfSatisfying(
            ValidationException.class,
            e -> {
              org.assertj.core.api.Assertions.assertThat(e.code())
                  .isEqualTo(ErrorCode.RECON_RULE_INVALID);
              org.assertj.core.api.Assertions.assertThat(e.getMessage()).isEqualTo(message);
            });
  }

  private static NewMatchingRule rule(String name, List<MatchingCriterion> criteria) {
    return new NewMatchingRule(name, "", criteria);
  }

  private static MatchingCriterion c(String field, String op, @Nullable BigDecimal drift) {
    return new MatchingCriterion(field, op, "", "", drift);
  }
}
