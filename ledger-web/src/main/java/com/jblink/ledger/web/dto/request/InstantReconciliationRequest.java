package com.jblink.ledger.web.dto.request;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * {@code POST /reconciliation/start-instant} (05 §11): {@code {external_transactions* (≤10000),
 * strategy, matching_rule_ids*, grouping_criteria, dry_run}}; an omitted strategy is {@code
 * ledger.reconciliation.default-strategy}.
 */
public record InstantReconciliationRequest(
    @Nullable List<ExternalTransaction> externalTransactions,
    @Nullable String strategy,
    @Nullable List<String> matchingRuleIds,
    @Nullable String groupingCriteria,
    @Nullable Boolean dryRun) {

  /**
   * One external transaction (Jblink {@code model.ExternalTransaction}); {@code amount} is an exact
   * decimal in major units (never a double).
   */
  public record ExternalTransaction(
      @Nullable String id,
      @Nullable BigDecimal amount,
      @Nullable String reference,
      @Nullable String currency,
      @Nullable String description,
      @Nullable Instant date,
      @Nullable String source) {}
}
