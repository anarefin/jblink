package com.jblink.ledger.web.dto.response;

import java.util.List;

/**
 * 200 of a bulk request sent with {@code dry_run: true} (03 §10; Jblink {@code
 * BulkTransactionPreview}): one preview per item, and in {@code cumulative} mode the batch's
 * combined effect per balance.
 */
public record BulkPreviewResponse(
    boolean dryRun,
    boolean wouldApply,
    boolean cumulative,
    boolean atomic,
    List<TransactionPreviewResponse> results,
    List<TransactionPreviewResponse.Balance> balances,
    List<String> notes) {}
