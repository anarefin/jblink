package com.jblink.ledger.web.controller;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.ValidationException;
import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.service.ExportService;
import com.jblink.ledger.service.TenantService;
import com.jblink.ledger.web.dto.request.CreateExportRequest;
import com.jblink.ledger.web.dto.response.ExportResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Platform-admin CSV exports to MinIO/S3 (jledger 17, D-117.2; a new non-Jblink path next to {@code
 * /admin/tenants}). {@code POST /admin/exports} starts an export of one tenant's transactions
 * and/or balance snapshots for a range of its business dates and answers 202 with the export {@code
 * pending}; {@code GET /admin/exports/{id}} reports its status, object keys and row counts. Under
 * {@code /admin/**}, so tenant credentials get 403.
 */
@RestController
@RequestMapping("/admin/exports")
public class AdminExportController {

  private final ExportService exports;
  private final TenantService tenants;

  public AdminExportController(ExportService exports, TenantService tenants) {
    this.exports = exports;
    this.tenants = tenants;
  }

  @ApiResponse(responseCode = "202", description = "Accepted")
  @PostMapping
  public ResponseEntity<ExportResponse> create(@RequestBody CreateExportRequest request) {
    if (request.tenant() == null || request.tenant().isBlank()) {
      throw new ValidationException(ErrorCode.GEN_MISSING_PARAMETER, "tenant is required");
    }
    String tenant = tenants.get(request.tenant().trim()).tenantId();
    LocalDate from = date("from", request.from());
    LocalDate to = date("to", request.to());
    List<String> kinds = request.kinds() == null ? ExportService.KINDS : request.kinds();
    return ResponseEntity.status(HttpStatus.ACCEPTED)
        .body(
            ExportResponse.of(
                TenantContext.callAs(
                    tenant, () -> exports.start(from, to, kinds, ExportService.TRIGGER_API))));
  }

  @GetMapping("/{id}")
  public ResponseEntity<ExportResponse> get(@PathVariable String id) {
    return ResponseEntity.ok(ExportResponse.of(exports.get(id)));
  }

  private static LocalDate date(String field, @Nullable String value) {
    if (value == null || value.isBlank()) {
      throw new ValidationException(ErrorCode.GEN_MISSING_PARAMETER, field + " is required");
    }
    try {
      return LocalDate.parse(value.trim());
    } catch (DateTimeParseException e) {
      throw new ValidationException(field + " must be an ISO date such as 2026-12-31");
    }
  }
}
