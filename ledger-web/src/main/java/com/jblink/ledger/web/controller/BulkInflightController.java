package com.jblink.ledger.web.controller;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.ValidationException;
import com.jblink.ledger.service.BulkInflightService;
import com.jblink.ledger.service.DryRunService;
import com.jblink.ledger.service.model.BulkInflightItem;
import com.jblink.ledger.service.model.InflightAction;
import com.jblink.ledger.web.dto.request.BulkInflightCommitRequest;
import com.jblink.ledger.web.dto.request.BulkInflightVoidRequest;
import com.jblink.ledger.web.dto.response.BulkInflightResponse;
import com.jblink.ledger.web.dto.response.BulkPreviewResponse;
import com.jblink.ledger.web.mapper.BulkInflightMapper;
import com.jblink.ledger.web.mapper.PreviewMapper;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * {@code POST /transactions/inflight/bulk/{commit|void}} (05 §5, 03 §7 IF-12), a port of Jblink
 * {@code BulkCommitInflight} and {@code BulkVoidInflight} ({@code api/transactions.go:838,910}).
 * The size (1–100, BK-7) and every item are checked before anything is acted on; then 200 with one
 * result per item, whatever the items' outcomes; with {@code dry_run}, 200 with one preview per
 * item. Scope: {@code transactions:write} (07 §5).
 */
@RestController
@RequestMapping("/transactions/inflight/bulk")
public class BulkInflightController {

  private final BulkInflightService bulk;
  private final DryRunService dryRuns;

  public BulkInflightController(BulkInflightService bulk, DryRunService dryRuns) {
    this.bulk = bulk;
    this.dryRuns = dryRuns;
  }

  @ApiResponse(
      responseCode = "200",
      description = "Per-item results, or a dry_run preview",
      content =
          @Content(
              schema = @Schema(oneOf = {BulkInflightResponse.class, BulkPreviewResponse.class})))
  @PostMapping("/commit")
  public ResponseEntity<?> commit(@RequestBody BulkInflightCommitRequest request) {
    List<BulkInflightCommitRequest.@Nullable Item> items =
        request.transactions() == null ? List.of() : request.transactions();
    checkSize(items.size(), "transactions");
    List<BulkInflightItem> mapped = new ArrayList<>(items.size());
    for (int i = 0; i < items.size(); i++) {
      mapped.add(
          BulkInflightMapper.commitItem(i, items.get(i), Boolean.TRUE.equals(request.dryRun())));
    }
    return run(InflightAction.COMMIT, mapped, request.skipQueue(), request.dryRun());
  }

  @ApiResponse(
      responseCode = "200",
      description = "Per-item results, or a dry_run preview",
      content =
          @Content(
              schema = @Schema(oneOf = {BulkInflightResponse.class, BulkPreviewResponse.class})))
  @PostMapping("/void")
  public ResponseEntity<?> voidAll(@RequestBody BulkInflightVoidRequest request) {
    List<@Nullable String> ids =
        request.transactionIds() == null ? List.of() : request.transactionIds();
    checkSize(ids.size(), "transaction_ids");
    List<BulkInflightItem> mapped = new ArrayList<>(ids.size());
    for (int i = 0; i < ids.size(); i++) {
      mapped.add(BulkInflightMapper.voidItem(i, ids.get(i)));
    }
    return run(InflightAction.VOID, mapped, request.skipQueue(), request.dryRun());
  }

  private ResponseEntity<?> run(
      InflightAction action,
      List<BulkInflightItem> items,
      @Nullable Boolean skipQueue,
      @Nullable Boolean dryRun) {
    if (Boolean.TRUE.equals(dryRun)) {
      // 03 §10: validated like a real request above, then projected; nothing is settled.
      return ResponseEntity.ok(
          PreviewMapper.toResponse(
              dryRuns.bulkInflight(action, items, Boolean.TRUE.equals(skipQueue))));
    }
    return ResponseEntity.ok(
        BulkInflightMapper.toResponse(bulk.act(action, items, Boolean.TRUE.equals(skipQueue))));
  }

  /** Jblink's messages: {@code <field> cannot be empty}, {@code too many <field>; max is 100}. */
  private static void checkSize(int size, String field) {
    if (size == 0) {
      throw new ValidationException(ErrorCode.TXN_BULK_EMPTY, field + " cannot be empty");
    }
    if (size > BulkInflightService.MAX_ITEMS) {
      throw new ValidationException(
          ErrorCode.TXN_BULK_LIMIT_EXCEEDED,
          "too many " + field + "; max is " + BulkInflightService.MAX_ITEMS);
    }
  }
}
