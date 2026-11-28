package com.jblink.ledger.service.model;

import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * {@code GET /transactions/{id}/lineage} (ticket 38; 05 §5, Jblink {@code TransactionLineage}).
 *
 * @param fundAllocation {@code meta_data.JBLINK_FUND_ALLOCATION}, {@code null} when not recorded
 * @param shadowTransactions the rows whose server-owned {@code _shadow_for} is this transaction
 */
public record TransactionLineage(
    String transactionId,
    @Nullable List<Map<String, Object>> fundAllocation,
    List<Transaction> shadowTransactions) {}
