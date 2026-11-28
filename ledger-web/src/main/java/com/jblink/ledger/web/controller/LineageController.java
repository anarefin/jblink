package com.jblink.ledger.web.controller;

import com.jblink.ledger.service.LineageQueryService;
import com.jblink.ledger.web.dto.response.BalanceLineageResponse;
import com.jblink.ledger.web.dto.response.TransactionLineageResponse;
import com.jblink.ledger.web.mapper.LineageMapper;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/**
 * Fund-lineage reads (ticket 38; 05 §3, §5), a port of Jblink {@code GetBalanceLineage} ({@code
 * api/balance.go:521}) and {@code GetTransactionLineage} ({@code api/transactions.go:676}). They
 * sit under the balances and transactions paths, so they need {@code balances:read} and {@code
 * transactions:read} (07 §5).
 */
@RestController
@Validated
public class LineageController {

  private final LineageQueryService lineage;

  public LineageController(LineageQueryService lineage) {
    this.lineage = lineage;
  }

  @GetMapping("/balances/{id}/lineage")
  public ResponseEntity<BalanceLineageResponse> balance(@PathVariable String id) {
    return ResponseEntity.ok(LineageMapper.toResponse(lineage.balanceLineage(id)));
  }

  @GetMapping("/transactions/{id}/lineage")
  public ResponseEntity<TransactionLineageResponse> transaction(@PathVariable String id) {
    return ResponseEntity.ok(LineageMapper.toResponse(lineage.transactionLineage(id)));
  }
}
