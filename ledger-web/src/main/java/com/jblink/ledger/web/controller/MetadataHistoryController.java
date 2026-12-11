package com.jblink.ledger.web.controller;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.ValidationException;
import com.jblink.ledger.service.MetadataHistoryService;
import com.jblink.ledger.service.MetadataHistoryService.Kind;
import com.jblink.ledger.web.dto.response.MetadataChangeResponse;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Versioned metadata (jledger 06, Q4, D-106b): every {@code meta_data} change of a ledger, balance
 * or transaction, oldest first, paged by {@code limit} (1 to 100, default 20) and {@code offset}.
 * Authorized under the entity's own read scope ({@code ledgers:read}, {@code balances:read}, {@code
 * transactions:read}); an unknown entity, or another tenant's, is 404.
 */
@RestController
public class MetadataHistoryController {

  static final String INVALID_LIMIT = "Invalid limit value";
  static final String INVALID_OFFSET = "Invalid offset value";

  private final MetadataHistoryService history;

  public MetadataHistoryController(MetadataHistoryService history) {
    this.history = history;
  }

  @GetMapping("/ledgers/{id}/metadata/history")
  public ResponseEntity<List<MetadataChangeResponse>> ledgerMetadataHistory(
      @PathVariable String id,
      @RequestParam(name = "limit", required = false) @Nullable String limit,
      @RequestParam(name = "offset", required = false) @Nullable String offset) {
    return page(Kind.LEDGER, id, limit, offset);
  }

  @GetMapping("/balances/{id}/metadata/history")
  public ResponseEntity<List<MetadataChangeResponse>> balanceMetadataHistory(
      @PathVariable String id,
      @RequestParam(name = "limit", required = false) @Nullable String limit,
      @RequestParam(name = "offset", required = false) @Nullable String offset) {
    return page(Kind.BALANCE, id, limit, offset);
  }

  @GetMapping("/transactions/{id}/metadata/history")
  public ResponseEntity<List<MetadataChangeResponse>> transactionMetadataHistory(
      @PathVariable String id,
      @RequestParam(name = "limit", required = false) @Nullable String limit,
      @RequestParam(name = "offset", required = false) @Nullable String offset) {
    return page(Kind.TRANSACTION, id, limit, offset);
  }

  private ResponseEntity<List<MetadataChangeResponse>> page(
      Kind kind, String id, @Nullable String limit, @Nullable String offset) {
    int size = (int) number(limit, MetadataHistoryService.DEFAULT_LIMIT, 1, INVALID_LIMIT);
    long skip = number(offset, 0, 0, INVALID_OFFSET);
    if (size > MetadataHistoryService.MAX_LIMIT) {
      throw new ValidationException(ErrorCode.GEN_VALIDATION_ERROR, INVALID_LIMIT);
    }
    return ResponseEntity.ok(
        history.history(kind, id, size, skip).stream()
            .map(c ->
                new MetadataChangeResponse(
                    c.id(),
                    c.entityType(),
                    c.entityId(),
                    c.changedBy(),
                    c.changedAt(),
                    c.oldValue(),
                    c.newValue()))
            .toList());
  }

  private static long number(@Nullable String value, long fallback, long min, String message) {
    if (value == null) {
      return fallback;
    }
    try {
      long n = Long.parseLong(value.trim());
      if (n >= min) {
        return n;
      }
    } catch (NumberFormatException e) {
      // falls through to the validation error
    }
    throw new ValidationException(ErrorCode.GEN_VALIDATION_ERROR, message);
  }
}
