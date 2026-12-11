package com.jblink.ledger.web.dto.response;

import com.jblink.ledger.service.model.Export;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * An export job (jledger 17): {@code POST /admin/exports} and {@code GET /admin/exports/{id}}.
 *
 * @param status {@code pending}, {@code running}, {@code done} or {@code failed}
 * @param objectKeys per kind, the object key in {@code bucket} (when done)
 * @param rowCounts per kind, the data rows written (when done)
 */
public record ExportResponse(
    String exportId,
    String tenantId,
    String from,
    String to,
    List<String> kinds,
    String trigger,
    String status,
    String bucket,
    Map<String, Object> objectKeys,
    Map<String, Object> rowCounts,
    @Nullable String error,
    Instant createdAt,
    @Nullable Instant startedAt,
    @Nullable Instant completedAt) {

  public static ExportResponse of(Export e) {
    return new ExportResponse(
        e.exportId(),
        e.tenantId(),
        e.from().toString(),
        e.to().toString(),
        e.kinds(),
        e.trigger(),
        e.status(),
        e.bucket(),
        e.objectKeys(),
        e.rowCounts(),
        e.error(),
        e.createdAt(),
        e.startedAt(),
        e.completedAt());
  }
}
