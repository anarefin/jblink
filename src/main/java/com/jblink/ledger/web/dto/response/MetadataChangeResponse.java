package com.jblink.ledger.web.dto.response;

import java.time.Instant;
import org.jspecify.annotations.Nullable;

/**
 * One entry of {@code GET /{ledgers|balances|transactions}/{id}/metadata/history} (jledger 06,
 * D-106b).
 *
 * @param id the history entry's id; entries are listed in this order, oldest first
 * @param entityType {@code ledger}, {@code balance} or {@code transaction}
 * @param changedBy the caller's SPIFFE ID; the database role for background work
 * @param oldValue the {@code meta_data} before the change
 * @param newValue the {@code meta_data} after the change
 */
public record MetadataChangeResponse(
    long id,
    String entityType,
    String entityId,
    String changedBy,
    Instant changedAt,
    @Nullable Object oldValue,
    @Nullable Object newValue) {}
