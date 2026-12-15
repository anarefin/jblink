package com.jblink.ledger.web.controller;

import com.jblink.ledger.service.DryRunService;
import com.jblink.ledger.service.RefundService;
import com.jblink.ledger.service.model.RefundRequest;
import com.jblink.ledger.web.dto.request.RefundTransactionRequest;
import com.jblink.ledger.web.dto.response.TransactionPreviewResponse;
import com.jblink.ledger.web.dto.response.TransactionResponse;
import com.jblink.ledger.web.mapper.PreviewMapper;
import com.jblink.ledger.web.mapper.TransactionMapper;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * {@code POST /refund-transaction/{id}} (05 §5; 03 §8), a port of Jblink {@code RefundTransaction}
 * ({@code api/transactions.go:242}). The body is optional; without one the refund is queued and
 * inherits the original's description and metadata. Scope: {@code transactions:write} (07 §5).
 */
@RestController
public class RefundController {

  private final RefundService refunds;
  private final DryRunService dryRuns;

  public RefundController(RefundService refunds, DryRunService dryRuns) {
    this.refunds = refunds;
    this.dryRuns = dryRuns;
  }

  /**
   * 201 with the refund (for a split or bulk parent, the first leg's refund); with {@code dry_run}
   * 200 with the projected reversal, and nothing is written (03 §10).
   */
  @ApiResponse(
      responseCode = "201",
      description = "The refund",
      content = @Content(schema = @Schema(implementation = TransactionResponse.class)))
  @ApiResponse(
      responseCode = "200",
      description = "dry_run preview",
      content = @Content(schema = @Schema(implementation = TransactionPreviewResponse.class)))
  @PostMapping("/refund-transaction/{id}")
  public ResponseEntity<?> refund(
      @PathVariable("id") String transactionId,
      @RequestBody(required = false) @Nullable RefundTransactionRequest request) {
    RefundRequest model =
        request == null
            ? RefundRequest.of(transactionId)
            : new RefundRequest(
                transactionId,
                Boolean.TRUE.equals(request.skipQueue()),
                request.description(),
                request.metaData() == null ? Map.of() : request.metaData(),
                Boolean.TRUE.equals(request.dryRun()));
    if (model.dryRun()) {
      return ResponseEntity.ok(PreviewMapper.toResponse(dryRuns.refund(model)));
    }
    return ResponseEntity.status(HttpStatus.CREATED)
        .body(TransactionMapper.toResponse(refunds.refund(model)));
  }
}
