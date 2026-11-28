package com.jblink.ledger.web.dto.request;

import java.math.BigDecimal;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * {@code POST /reconciliation/matching-rules} and {@code PUT …/{id}} (05 §11). Every field is
 * optional here: the service validates the rule (08 §5.2) and answers {@code RECON_RULE_INVALID}.
 */
public record MatchingRuleRequest(
    @Nullable String name, @Nullable String description, @Nullable List<Criterion> criteria) {

  /** One criterion; {@code allowable_drift} is an exact decimal (never a double, AM-6). */
  public record Criterion(
      @Nullable String field,
      @Nullable String operator,
      @Nullable String value,
      @Nullable String pattern,
      @Nullable BigDecimal allowableDrift) {}
}
