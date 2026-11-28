package com.jblink.ledger.web.dto.request;

import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * {@code POST /transactions/inflight/bulk/void} (05 §5; Blnk {@code
 * api/model.BulkInflightVoidRequest}). {@code dry_run} is ticket 25.
 */
public record BulkInflightVoidRequest(
    @Nullable List<@Nullable String> transactionIds,
    @Nullable Boolean skipQueue,
    @Nullable Boolean dryRun) {}
