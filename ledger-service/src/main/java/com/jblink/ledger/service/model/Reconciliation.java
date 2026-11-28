package com.jblink.ledger.service.model;

import java.time.Instant;
import org.jspecify.annotations.Nullable;

/**
 * A reconciliation run (01 §3.10), {@code recon_<uuidv7>}, of the bound tenant.
 *
 * @param status started, in_progress, completed or failed
 * @param matchedTransactions recorded match rows; set when the run completes
 * @param unmatchedTransactions recorded misses; set when the run completes
 */
public record Reconciliation(
    String reconciliationId,
    String uploadId,
    String status,
    int matchedTransactions,
    int unmatchedTransactions,
    boolean dryRun,
    @Nullable Instant startedAt,
    @Nullable Instant completedAt) {}
