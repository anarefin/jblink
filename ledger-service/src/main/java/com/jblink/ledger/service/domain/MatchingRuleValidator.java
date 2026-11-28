package com.jblink.ledger.service.domain;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.ValidationException;
import com.jblink.ledger.common.util.Money;
import com.jblink.ledger.service.model.MatchingCriterion;
import com.jblink.ledger.service.model.NewMatchingRule;
import java.math.BigDecimal;
import java.util.Set;

/**
 * Matching-rule validation (08 §5.2), a port of Jblink {@code reconciliation.go} {@code
 * validateRule}, {@code validateCriteria} and {@code validateDrift}, with the messages kept.
 *
 * <p>Drift: as in Jblink, an {@code equals} criterion on {@code amount} takes a fraction 0–1 and on
 * {@code date} non-negative seconds. Beyond Jblink (ticket 35), a {@code contains} criterion takes
 * a similarity percentage 0–100. Any drift must also be a printable decimal (at most 18 decimal
 * places and below 10^15), because it is stored and answered as a plain JSON number.
 */
public final class MatchingRuleValidator {

  public static final Set<String> FIELDS =
      Set.of("amount", "date", "description", "reference", "currency");
  public static final Set<String> OPERATORS =
      Set.of("equals", "greater_than", "less_than", "contains");

  private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

  /** An {@code allowable_drift} has at most this many decimal places. */
  public static final int DRIFT_MAX_SCALE = 18;

  /** An {@code allowable_drift} has at most this many whole digits (below 10^15). */
  public static final int DRIFT_MAX_INTEGER_DIGITS = 15;

  public static final String DRIFT_OUT_OF_RANGE = "allowable_drift is out of range";

  private MatchingRuleValidator() {}

  /**
   * Checks the rule and every criterion.
   *
   * @throws ValidationException {@code RECON_RULE_INVALID} with the first problem found
   */
  public static void validate(NewMatchingRule rule) {
    if (rule.name().isBlank()) {
      throw invalid("rule name is required");
    }
    if (rule.criteria().isEmpty()) {
      throw invalid("at least one matching criteria is required");
    }
    rule.criteria().forEach(MatchingRuleValidator::validate);
  }

  private static void validate(MatchingCriterion c) {
    if (c.field().isEmpty() || c.operator().isEmpty()) {
      throw invalid("field and operator are required for each criteria");
    }
    if (!OPERATORS.contains(c.operator())) {
      throw invalid("invalid operator");
    }
    if (!FIELDS.contains(c.field())) {
      throw invalid("invalid field");
    }
    BigDecimal drift = c.allowableDrift();
    if (drift == null) {
      return;
    }
    if (!isDriftInRange(drift)) {
      throw invalid(DRIFT_OUT_OF_RANGE);
    }
    if (c.operator().equals("contains")) {
      if (drift.signum() < 0 || drift.compareTo(HUNDRED) > 0) {
        throw invalid("drift for contains must be between 0 and 100 (similarity percentage)");
      }
    } else if (c.operator().equals("equals")) {
      if (c.field().equals("amount")
          && (drift.signum() < 0 || drift.compareTo(BigDecimal.ONE) > 0)) {
        throw invalid("drift for amount must be between 0 and 1 (fraction, e.g. 0.01 = 1%)");
      }
      if (c.field().equals("date") && drift.signum() < 0) {
        throw invalid("drift for date must be non-negative (seconds)");
      }
    }
  }

  /**
   * Whether {@code drift} is within {@link #DRIFT_MAX_SCALE} decimals and {@link
   * #DRIFT_MAX_INTEGER_DIGITS} whole digits ({@link Money#isBounded(BigDecimal, int, int)}); the
   * web layer checks a request's drift with it before any arithmetic (05 protocol), this class
   * again for every other caller.
   */
  public static boolean isDriftInRange(BigDecimal drift) {
    return Money.isBounded(drift, DRIFT_MAX_SCALE, DRIFT_MAX_INTEGER_DIGITS);
  }

  private static ValidationException invalid(String message) {
    return new ValidationException(ErrorCode.RECON_RULE_INVALID, message);
  }
}
