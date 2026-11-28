package com.jblink.ledger.service.model;

import java.util.List;

/**
 * The projected effect of a batch evaluated with {@code dry_run} (03 §10; Jblink {@code
 * BulkTransactionPreview}): {@code POST /transactions/bulk} or a bulk inflight action.
 *
 * @param wouldApply every item would apply
 * @param cumulative items were projected in order against each other's effects (every item runs
 *     synchronously, one after another); otherwise each against the balances as they stand
 * @param atomic the batch's {@code atomic} flag
 * @param results one projection per item, in request order
 * @param balances the batch's combined effect per balance; only in cumulative mode
 * @param notes advisory facts about the batch
 */
public record BulkPreview(
    boolean wouldApply,
    boolean cumulative,
    boolean atomic,
    List<TransactionPreview> results,
    List<TransactionPreview.BalanceProjection> balances,
    List<String> notes) {

  public BulkPreview {
    results = List.copyOf(results);
    balances = List.copyOf(balances);
    notes = List.copyOf(notes);
  }
}
