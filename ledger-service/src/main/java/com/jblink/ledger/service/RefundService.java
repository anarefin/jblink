package com.jblink.ledger.service;

import com.jblink.ledger.service.model.RefundRequest;
import com.jblink.ledger.service.model.Transaction;

/** Refunds of the bound tenant (03 §8), a port of Jblink {@code transaction_refunds.go}. */
public interface RefundService {

  /**
   * Refunds {@code request.transactionId()}: an APPLIED or VOID transaction, a queued transaction
   * through its queue copy (or behind it, while it is still QUEUED), or every leg of a split or
   * bulk parent. Refunds of one transaction are serialized, so the money moves back once.
   *
   * @return the refund (for a parent, the first leg's), QUEUED unless {@code skip_queue}
   * @throws com.jblink.ledger.common.exception.NotFoundException {@code TXN_NOT_FOUND}
   * @throws com.jblink.ledger.common.exception.ValidationException {@code
   *     TXN_INVALID_STATUS_ACTION} for any other status
   * @throws com.jblink.ledger.common.exception.ConflictException {@code TXN_ALREADY_REFUNDED}
   * @throws com.jblink.ledger.common.exception.ResourceLockedException {@code GEN_RESOURCE_LOCKED}
   */
  Transaction refund(RefundRequest request);
}
