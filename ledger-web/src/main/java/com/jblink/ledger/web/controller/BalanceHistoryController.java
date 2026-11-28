package com.jblink.ledger.web.controller;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.ValidationException;
import com.jblink.ledger.service.BalanceHistoryService;
import com.jblink.ledger.service.BalanceSnapshotService;
import com.jblink.ledger.service.model.BalanceAtTime;
import com.jblink.ledger.web.dto.response.BalanceAtTimeResponse;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Historical balances and snapshots (05 §3, 03 §12), a port of Jblink {@code api/balance.go}
 * ({@code GetBalanceAtTime}, {@code TakeBalanceSnapshots}). Kept apart from {@link
 * BalanceController} so the balance CRUD routes stay untouched; {@code /balances-snapshots} maps to
 * the balances resource (07 §5).
 */
@RestController
@Validated
public class BalanceHistoryController {

  static final String INVALID_TIMESTAMP =
      "invalid timestamp format. Please use ISO 8601 format (e.g., 2024-01-01T15:04:05Z)";
  static final String INVALID_BATCH_SIZE = "invalid batch_size value";
  static final String SNAPSHOTS_STARTED = "Snapshotting in progress. should be completed shortly";

  private final BalanceHistoryService history;
  private final BalanceSnapshotService snapshots;

  public BalanceHistoryController(BalanceHistoryService history, BalanceSnapshotService snapshots) {
    this.history = history;
    this.snapshots = snapshots;
  }

  /**
   * {@code timestamp} is required and RFC 3339; {@code from_source} is {@code true} or {@code 1}.
   */
  @GetMapping("/balances/{id}/at")
  public ResponseEntity<BalanceAtTimeResponse> at(
      @PathVariable String id,
      @RequestParam(name = "timestamp", required = false) @Nullable String timestamp,
      @RequestParam(name = "from_source", required = false) @Nullable String fromSource) {
    BalanceAtTime at =
        history.balanceAt(id, utc(timestamp), "true".equals(fromSource) || "1".equals(fromSource));
    return ResponseEntity.ok(
        new BalanceAtTimeResponse(
            new BalanceAtTimeResponse.Amounts(
                at.balance(), at.debitBalance(), at.creditBalance(), at.currency(), at.balanceId()),
            at.timestamp(),
            at.fromSource()));
  }

  /** Starts snapshotting the tenant's balances in the background (05 §3). */
  @PostMapping("/balances-snapshots")
  public ResponseEntity<Map<String, String>> snapshot(
      @RequestParam(name = "batch_size", required = false) @Nullable String batchSize) {
    snapshots.startSnapshots(batchSize(batchSize));
    return ResponseEntity.ok(Map.of("message", SNAPSHOTS_STARTED));
  }

  /** 03 §12: an RFC 3339 timestamp, converted to UTC. */
  static Instant utc(@Nullable String timestamp) {
    if (timestamp == null || timestamp.isBlank()) {
      throw new ValidationException(ErrorCode.BAL_INVALID_TIMESTAMP, INVALID_TIMESTAMP);
    }
    try {
      return OffsetDateTime.parse(timestamp, DateTimeFormatter.ISO_OFFSET_DATE_TIME).toInstant();
    } catch (DateTimeParseException e) {
      throw new ValidationException(ErrorCode.BAL_INVALID_TIMESTAMP, INVALID_TIMESTAMP);
    }
  }

  private static int batchSize(@Nullable String value) {
    if (value == null) {
      return BalanceSnapshotService.DEFAULT_BATCH_SIZE;
    }
    try {
      int size = Integer.parseInt(value.trim());
      if (size > 0) {
        return size;
      }
    } catch (NumberFormatException e) {
      // falls through to the validation error
    }
    throw new ValidationException(ErrorCode.GEN_VALIDATION_ERROR, INVALID_BATCH_SIZE);
  }
}
