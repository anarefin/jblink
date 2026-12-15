package com.jblink.ledger.service.model;

import java.util.List;
import org.jspecify.annotations.Nullable;

/** The client's part of a matching rule, for create and for update (05 §11). */
public record NewMatchingRule(
    String name, @Nullable String description, List<MatchingCriterion> criteria) {

  public NewMatchingRule {
    criteria = List.copyOf(criteria);
  }
}
