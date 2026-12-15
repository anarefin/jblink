package com.jblink.ledger.web.dto.request;

import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * {@code POST /transactions/bulk} (05 §5; Jblink {@code api/model.BulkTransactionRequest}). Each
 * item is a {@code POST /transactions} body and is validated by the same rules, one at a time,
 * after the batch size is checked; the controller does that so the failing item's index can be
 * reported. {@code dry_run} previews the batch (03 §10).
 */
public record BulkTransactionRequest(
    @Nullable List<@Nullable RecordTransactionRequest> transactions,
    @Nullable Boolean inflight,
    @Nullable Boolean atomic,
    @Nullable Boolean runAsync,
    @Nullable Boolean skipQueue,
    @Nullable Boolean dryRun) {}
