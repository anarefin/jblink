package com.jblink.ledger.web.controller;

import com.jblink.ledger.service.SplitTransactionService;
import com.jblink.ledger.service.TransactionService;
import com.jblink.ledger.web.dto.request.RecordTransactionRequest;
import com.jblink.ledger.web.dto.response.TransactionResponse;
import com.jblink.ledger.web.mapper.TransactionMapper;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Transactions (05 §5), a port of Blnk {@code api/transactions.go}. Ticket 08 serves {@code POST
 * /transactions} with {@code skip_queue}; the queries arrive with ticket 11.
 */
@RestController
@Validated
@RequestMapping("/transactions")
public class TransactionController {

  private final TransactionService transactions;
  private final SplitTransactionService splits;

  public TransactionController(TransactionService transactions, SplitTransactionService splits) {
    this.transactions = transactions;
    this.splits = splits;
  }

  /** 201 with the stored row (03 §3 step 5, TE-3); a lock timeout is 423 with Retry-After. */
  @PostMapping
  public ResponseEntity<TransactionResponse> record(
      @Valid @RequestBody RecordTransactionRequest request) {
    if (TransactionMapper.isSplit(request)) {
      // 03 §5: the original with each leg's transaction_id.
      return ResponseEntity.status(HttpStatus.CREATED)
          .body(
              TransactionMapper.toResponse(splits.record(TransactionMapper.toSplitModel(request))));
    }
    return ResponseEntity.status(HttpStatus.CREATED)
        .body(
            TransactionMapper.toResponse(transactions.record(TransactionMapper.toModel(request))));
  }
}
