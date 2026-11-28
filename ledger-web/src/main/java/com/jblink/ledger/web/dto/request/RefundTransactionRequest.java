package com.jblink.ledger.web.dto.request;

import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * The optional body of {@code POST /refund-transaction/{id}} (05 §5; Blnk {@code
 * refundTransactionRequest}). It carries no amount: a refund moves the stored amount back. {@code
 * dry_run} is ticket 25.
 */
public record RefundTransactionRequest(
    @Nullable Boolean skipQueue,
    @Nullable String description,
    @Nullable Map<String, Object> metaData,
    @Nullable Boolean dryRun) {}
