package com.jblink.ledger.web.dto.response;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * {@code GET /transactions/{id}/lineage} (05 §5; Jblink {@code TransactionLineage}, in its field
 * order): {@code fund_allocation} is omitted when not recorded.
 */
public record TransactionLineageResponse(
    String transactionId,
    @JsonInclude(JsonInclude.Include.NON_EMPTY) @Nullable List<Map<String, Object>> fundAllocation,
    List<TransactionResponse> shadowTransactions) {}
