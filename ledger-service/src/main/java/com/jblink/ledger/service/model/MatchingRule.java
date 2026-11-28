package com.jblink.ledger.service.model;

import java.time.Instant;
import java.util.List;

/** A stored matching rule (01 §3.10), {@code rule_<uuidv7>}, of the bound tenant. */
public record MatchingRule(
    String ruleId,
    String name,
    String description,
    List<MatchingCriterion> criteria,
    Instant createdAt,
    Instant updatedAt) {

  public MatchingRule {
    criteria = List.copyOf(criteria);
  }
}
