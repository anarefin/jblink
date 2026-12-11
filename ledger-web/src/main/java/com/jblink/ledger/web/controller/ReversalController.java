package com.jblink.ledger.web.controller;

import com.jblink.ledger.service.ReversalService;
import com.jblink.ledger.web.dto.response.TransactionResponse;
import com.jblink.ledger.web.mapper.TransactionMapper;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * {@code POST /transactions/{id}/reverse} (jledger 06, Q4, D-106): the linked reversal of an
 * APPLIED transaction, the only way to correct committed money. No body. Scope: {@code
 * transactions:write}.
 */
@RestController
public class ReversalController {

  private final ReversalService reversals;

  public ReversalController(ReversalService reversals) {
    this.reversals = reversals;
  }

  /**
   * 201 with the reversal (APPLIED); 409 {@code TXN_ALREADY_REVERSED}, 400 {@code
   * TXN_INVALID_STATUS_ACTION}, 404 {@code TXN_NOT_FOUND}.
   */
  @ApiResponse(
      responseCode = "201",
      description = "The reversal",
      content = @Content(schema = @Schema(implementation = TransactionResponse.class)))
  @PostMapping("/transactions/{id}/reverse")
  public ResponseEntity<TransactionResponse> reverseTransaction(
      @PathVariable("id") String transactionId) {
    return ResponseEntity.status(HttpStatus.CREATED)
        .body(TransactionMapper.toResponse(reversals.reverse(transactionId)));
  }
}
