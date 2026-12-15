package com.jblink.ledger.web.controller;

import com.jblink.ledger.service.DryRunService;
import com.jblink.ledger.service.InflightService;
import com.jblink.ledger.service.model.InflightActionRequest;
import com.jblink.ledger.service.model.InflightActionResult;
import com.jblink.ledger.web.dto.request.InflightUpdateRequest;
import com.jblink.ledger.web.dto.response.QueuedInflightResponse;
import com.jblink.ledger.web.dto.response.TransactionPreviewResponse;
import com.jblink.ledger.web.dto.response.TransactionResponse;
import com.jblink.ledger.web.mapper.InflightMapper;
import com.jblink.ledger.web.mapper.PreviewMapper;
import com.jblink.ledger.web.mapper.TransactionMapper;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * {@code PUT /transactions/inflight/{txID}} (05 §5; 03 §7), a port of Jblink {@code
 * UpdateInflightStatus} ({@code api/transactions.go:471}): commit all or part of a hold, or void
 * what is left.
 */
@RestController
public class InflightTransactionController {

  private final InflightService inflight;
  private final DryRunService dryRuns;

  public InflightTransactionController(InflightService inflight, DryRunService dryRuns) {
    this.inflight = inflight;
    this.dryRuns = dryRuns;
  }

  /**
   * 200 with the child row (IF-9), with an earlier identical action's child (IF-8), or, when queued
   * (the default), the still-INFLIGHT hold plus {@code "queued": true} (IF-7); a second pending
   * action on the transaction is 409. With {@code dry_run}, after the same validation: 200 with the
   * projected settlement, and nothing is settled, locked or queued (03 §10).
   */
  @ApiResponse(
      responseCode = "200",
      description = "The child transaction; queued:true when queued; or a dry_run preview",
      content =
          @Content(
              schema =
                  @Schema(
                      oneOf = {
                        TransactionResponse.class,
                        QueuedInflightResponse.class,
                        TransactionPreviewResponse.class
                      })))
  @PutMapping("/transactions/inflight/{txID}")
  public ResponseEntity<?> update(
      @PathVariable("txID") String transactionId, @RequestBody InflightUpdateRequest request) {
    InflightActionRequest model = InflightMapper.toModel(transactionId, request);
    if (Boolean.TRUE.equals(request.dryRun())) {
      return ResponseEntity.ok(PreviewMapper.toResponse(dryRuns.inflight(model)));
    }
    InflightActionResult result = inflight.act(model);
    if (result.queued()) {
      return ResponseEntity.ok(
          new QueuedInflightResponse(TransactionMapper.toResponse(result.transaction())));
    }
    return ResponseEntity.ok(TransactionMapper.toResponse(result.transaction()));
  }
}
