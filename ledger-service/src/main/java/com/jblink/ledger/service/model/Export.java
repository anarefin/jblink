package com.jblink.ledger.service.model;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * A CSV export job (jledger 17).
 *
 * @param status {@code pending}, {@code running}, {@code done} or {@code failed}
 * @param trigger {@code API} or {@code EOD}
 * @param bucket where the objects are
 * @param objectKeys per kind, the object written (set when done)
 * @param rowCounts per kind, the data rows written (set when done)
 * @param error why it failed
 */
public record Export(
    String exportId,
    String tenantId,
    LocalDate from,
    LocalDate to,
    List<String> kinds,
    String trigger,
    String status,
    String bucket,
    Map<String, Object> objectKeys,
    Map<String, Object> rowCounts,
    @Nullable String error,
    Instant createdAt,
    @Nullable Instant startedAt,
    @Nullable Instant completedAt) {}
