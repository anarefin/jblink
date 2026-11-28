package com.jblink.ledger.web.dto.response;

import java.time.Instant;
import org.jspecify.annotations.Nullable;

/**
 * {@code GET /reconciliation/{id}} (05 §11, 01 §3.10): {@code {reconciliation_id, upload_id,
 * status, matched_transactions, unmatched_transactions, is_dry_run, started_at, completed_at}};
 * {@code completed_at} is {@code null} until the run completes.
 */
public record ReconciliationResponse(
    String reconciliationId,
    String uploadId,
    String status,
    int matchedTransactions,
    int unmatchedTransactions,
    boolean isDryRun,
    @Nullable Instant startedAt,
    @Nullable Instant completedAt) {}
