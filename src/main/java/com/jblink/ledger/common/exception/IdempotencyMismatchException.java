package com.jblink.ledger.common.exception;

import java.util.Map;

/**
 * D-13: the transaction reference exists, but the request fingerprint differs (or the stored row
 * has no fingerprint). {@code error_detail.details} names the stored transaction.
 */
public class IdempotencyMismatchException extends ConflictException {

  public IdempotencyMismatchException(String transactionId, String reference) {
    super(
        ErrorCode.TXN_IDEMPOTENCY_MISMATCH,
        "reference " + reference + " has already been used with a different request",
        Map.of("transaction_id", transactionId, "reference", reference));
  }
}
