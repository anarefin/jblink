package com.jblink.ledger.web.controller;

import com.jblink.ledger.service.RefundService;
import com.jblink.ledger.service.model.RefundRequest;
import com.jblink.ledger.web.dto.request.RefundTransactionRequest;
import com.jblink.ledger.web.dto.response.TransactionResponse;
import com.jblink.ledger.web.mapper.TransactionMapper;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * {@code POST /refund-transaction/{id}} (05 §5; 03 §8), a port of Blnk {@code RefundTransaction}
 * ({@code api/transactions.go:242}). The body is optional; without one the refund is queued and
 * inherits the original's description and metadata. Scope: {@code transactions:write} (07 §5).
 */
@RestController
public class RefundController {

  private final RefundService refunds;

  public RefundController(RefundService refunds) {
    this.refunds = refunds;
  }

  /** 201 with the refund (for a split or bulk parent, the first leg's refund). */
  @PostMapping("/refund-transaction/{id}")
  public ResponseEntity<TransactionResponse> refund(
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
    return ResponseEntity.status(HttpStatus.CREATED)
        .body(TransactionMapper.toResponse(refunds.refund(model)));
  }
}
