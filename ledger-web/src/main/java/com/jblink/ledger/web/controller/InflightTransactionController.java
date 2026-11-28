package com.jblink.ledger.web.controller;

import com.jblink.ledger.service.InflightService;
import com.jblink.ledger.service.model.InflightActionResult;
import com.jblink.ledger.web.dto.request.InflightUpdateRequest;
import com.jblink.ledger.web.dto.response.QueuedInflightResponse;
import com.jblink.ledger.web.mapper.InflightMapper;
import com.jblink.ledger.web.mapper.TransactionMapper;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * {@code PUT /transactions/inflight/{txID}} (05 §5; 03 §7), a port of Blnk {@code
 * UpdateInflightStatus} ({@code api/transactions.go:471}): commit all or part of a hold, or void
 * what is left.
 */
@RestController
public class InflightTransactionController {

  private final InflightService inflight;

  public InflightTransactionController(InflightService inflight) {
    this.inflight = inflight;
  }

  /**
   * 200 with the child row (IF-9), with an earlier identical action's child (IF-8), or, when queued
   * (the default), the still-INFLIGHT hold plus {@code "queued": true} (IF-7); a second pending
   * action on the transaction is 409.
   */
  @PutMapping("/transactions/inflight/{txID}")
  public ResponseEntity<?> update(
      @PathVariable("txID") String transactionId, @RequestBody InflightUpdateRequest request) {
    InflightActionResult result = inflight.act(InflightMapper.toModel(transactionId, request));
    if (result.queued()) {
      return ResponseEntity.ok(
          new QueuedInflightResponse(TransactionMapper.toResponse(result.transaction())));
    }
    return ResponseEntity.ok(TransactionMapper.toResponse(result.transaction()));
  }
}
