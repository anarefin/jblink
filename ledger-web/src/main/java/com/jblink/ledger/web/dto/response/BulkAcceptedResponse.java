package com.jblink.ledger.web.dto.response;

/** 202 of {@code POST /transactions/bulk} with {@code run_async} (BK-6). */
public record BulkAcceptedResponse(String message, String batchId, String status) {}
