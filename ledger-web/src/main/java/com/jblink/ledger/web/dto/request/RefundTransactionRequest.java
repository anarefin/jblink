package com.jblink.ledger.web.dto.request;

import com.jblink.ledger.web.dto.MetaDataDocs;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * The optional body of {@code POST /refund-transaction/{id}} (05 §5; Jblink {@code
 * refundTransactionRequest}). It carries no amount: a refund moves the stored amount back. {@code
 * dry_run} previews the refund (03 §10).
 */
public record RefundTransactionRequest(
    @Nullable Boolean skipQueue,
    @Nullable String description,
    @Schema(description = MetaDataDocs.DESCRIPTION) @Nullable Map<String, Object> metaData,
    @Nullable Boolean dryRun) {}
