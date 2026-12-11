package com.jblink.ledger.service.model;

import java.time.Instant;
import org.jspecify.annotations.Nullable;

/**
 * One versioned {@code meta_data} change (jledger 06, D-106b), as the database trigger recorded it.
 *
 * @param entityType {@code ledger}, {@code balance} or {@code transaction}
 * @param changedBy the API key id, JWT subject or {@code master_key}; the database role for changes
 *     made by background work
 * @param oldValue the {@code meta_data} before the change
 * @param newValue the {@code meta_data} after the change
 */
public record MetadataChange(
    long id,
    String entityType,
    String entityId,
    String changedBy,
    Instant changedAt,
    @Nullable Object oldValue,
    @Nullable Object newValue) {}
