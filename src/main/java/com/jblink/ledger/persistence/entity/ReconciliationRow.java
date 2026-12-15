package com.jblink.ledger.persistence.entity;

import java.time.Instant;
import org.jspecify.annotations.Nullable;

/**
 * A row of {@code ledger.reconciliations} (02 §2.13, V36.1).
 *
 * @param matchingRules the snapshot of the run's rules as JSONB text; the service owns its shape
 */
public record ReconciliationRow(
    String reconciliationId,
    String uploadId,
    String status,
    int matchedTransactions,
    int unmatchedTransactions,
    boolean dryRun,
    @Nullable Instant startedAt,
    @Nullable Instant completedAt,
    @Nullable String strategy,
    @Nullable String groupingCriteria,
    @Nullable String matchingRules) {}
