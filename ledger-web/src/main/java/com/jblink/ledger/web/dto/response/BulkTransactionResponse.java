package com.jblink.ledger.web.dto.response;

/** 201 of {@code POST /transactions/bulk} (BK-3): {@code status} is applied or inflight. */
public record BulkTransactionResponse(String batchId, String status, int transactionCount) {}
