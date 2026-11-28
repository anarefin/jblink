package com.jblink.ledger.web.dto.request;

import java.math.BigDecimal;
import org.jspecify.annotations.Nullable;

/**
 * {@code PUT /transactions/inflight/{txID}} (05 §5; Jblink {@code api/model.InflightUpdate}).
 * Amounts are read as decimals and checked by {@link com.jblink.ledger.web.mapper.InflightMapper}
 * before anything reads their digits. {@code dry_run} previews the action (03 §10).
 */
public record InflightUpdateRequest(
    @Nullable String status,
    @Nullable BigDecimal amount,
    @Nullable BigDecimal preciseAmount,
    @Nullable Boolean skipQueue,
    @Nullable String reference,
    @Nullable Boolean dryRun) {}
