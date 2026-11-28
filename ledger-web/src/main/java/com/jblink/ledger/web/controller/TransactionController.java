package com.jblink.ledger.web.controller;

import com.jblink.ledger.service.SplitTransactionService;
import com.jblink.ledger.service.TransactionService;
import com.jblink.ledger.service.model.RecordedTransaction;
import com.jblink.ledger.service.model.SplitTransaction;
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

  /** Set on a 200 that replays the stored row of an earlier identical request (TE-2a). */
  public static final String REPLAYED_HEADER = "Idempotent-Replayed";

  private final TransactionService transactions;
  private final SplitTransactionService splits;

  public TransactionController(TransactionService transactions, SplitTransactionService splits) {
    this.transactions = transactions;
    this.splits = splits;
  }

  /**
   * 201 with the stored row (03 §3 step 5, TE-3), or for a split the original with each leg's id
   * (03 §5); a lock timeout is 423 with Retry-After. A resend of an earlier request under its
   * reference is 200 with that row and {@value #REPLAYED_HEADER} {@code : true} (03 §3.1).
   */
  @PostMapping
  public ResponseEntity<TransactionResponse> record(
      @Valid @RequestBody RecordTransactionRequest request) {
    if (TransactionMapper.isSplit(request)) {
      SplitTransaction split = splits.record(TransactionMapper.toSplitModel(request));
      return respond(TransactionMapper.toResponse(split), split.replayed());
    }
    RecordedTransaction recorded = transactions.submit(TransactionMapper.toModel(request));
    return respond(TransactionMapper.toResponse(recorded.transaction()), recorded.replayed());
  }

  private static ResponseEntity<TransactionResponse> respond(
      TransactionResponse body, boolean replayed) {
    if (replayed) {
      return ResponseEntity.ok().header(REPLAYED_HEADER, "true").body(body);
    }
    return ResponseEntity.status(HttpStatus.CREATED).body(body);
  }
}
