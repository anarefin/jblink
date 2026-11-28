package com.jblink.ledger.web.dto.request;

import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * {@code POST /transactions/inflight/bulk/void} (05 §5; Jblink {@code
 * api/model.BulkInflightVoidRequest}). {@code dry_run} previews the items (03 §10).
 */
public record BulkInflightVoidRequest(
    @Nullable List<@Nullable String> transactionIds,
    @Nullable Boolean skipQueue,
    @Nullable Boolean dryRun) {}
