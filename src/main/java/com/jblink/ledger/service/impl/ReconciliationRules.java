package com.jblink.ledger.service.impl;

import com.jblink.ledger.service.model.MatchingCriterion;
import java.util.List;
import tools.jackson.core.StreamWriteFeature;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.json.JsonMapper;

/**
 * The snapshot of a run's matching rules stored in {@code reconciliations.matching_rules} (V36.1):
 * {@code [{rule_id, criteria:[{field, operator, value, pattern, allowable_drift}]}]}.
 */
final class ReconciliationRules {

  record Snapshot(String ruleId, List<MatchingCriterion> criteria) {
    Snapshot {
      criteria = List.copyOf(criteria);
    }
  }

  private static final JsonMapper JSON =
      JsonMapper.builder()
          .propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
          .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
          .enable(StreamWriteFeature.WRITE_BIGDECIMAL_AS_PLAIN)
          .build();

  private static final TypeReference<List<Snapshot>> SNAPSHOTS = new TypeReference<>() {};

  private ReconciliationRules() {}

  static String write(List<Snapshot> rules) {
    return JSON.writeValueAsString(rules);
  }

  /** Each rule as its list of criteria, as the matcher takes them. */
  static List<List<MatchingCriterion>> read(String json) {
    List<Snapshot> rules = JSON.readValue(json, SNAPSHOTS);
    return rules.stream().map(Snapshot::criteria).toList();
  }
}
