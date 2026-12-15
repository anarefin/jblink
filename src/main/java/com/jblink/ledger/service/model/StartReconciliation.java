package com.jblink.ledger.service.model;

import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * What a run is started with (05 §11).
 *
 * @param strategy {@code one_to_one}, {@code one_to_many} or {@code many_to_one}; {@code null}
 *     means {@code ledger.reconciliation.default-strategy}
 * @param groupingCriteria the grouping of {@code one_to_many} (internal: a transaction column or
 *     {@code meta_data.<key>}) and {@code many_to_one} (external: a statement column)
 */
public record StartReconciliation(
    @Nullable String strategy,
    List<String> matchingRuleIds,
    @Nullable String groupingCriteria,
    boolean dryRun) {

  public StartReconciliation {
    matchingRuleIds = List.copyOf(matchingRuleIds);
  }
}
