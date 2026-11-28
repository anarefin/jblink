package com.jblink.ledger.web.dto.response;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/** A matching rule (05 §11, Jblink {@code model.MatchingRule}). */
public record MatchingRuleResponse(
    String ruleId,
    Instant createdAt,
    Instant updatedAt,
    String name,
    String description,
    List<Criterion> criteria) {

  /** Jblink {@code model.MatchingCriteria}: absent text is {@code ""}, absent drift 0. */
  public record Criterion(
      String field, String operator, String value, String pattern, BigDecimal allowableDrift) {}
}
