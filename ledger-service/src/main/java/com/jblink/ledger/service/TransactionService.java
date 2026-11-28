package com.jblink.ledger.service;

import com.jblink.ledger.service.model.NewTransaction;
import com.jblink.ledger.service.model.RecordedTransaction;
import com.jblink.ledger.service.model.Transaction;

/**
 * Transactions of the bound tenant (03, 05 §5), a port of Jblink {@code transaction_queue.go} and
 * {@code transaction_execution.go}. Ticket 08 records {@code skip_queue} transactions; the queued
 * path (13), splits (10), idempotent replay (09), queries (11) and holds (20) extend it.
 */
public interface TransactionService {

  /**
   * Records a transaction. With {@code skip_queue} it is applied before returning (03 §4) and the
   * single stored row is returned, APPLIED.
   *
   * @throws com.jblink.ledger.common.exception.ValidationException {@code TXN_INVALID_AMOUNT},
   *     {@code TXN_VALIDATION_ERROR} (currency or precision mismatch, or a mode not available yet)
   *     or {@code TXN_INSUFFICIENT_FUNDS}
   * @throws com.jblink.ledger.common.exception.NotFoundException {@code BAL_NOT_FOUND}
   * @throws com.jblink.ledger.common.exception.ConflictException {@code TXN_DUPLICATE_REFERENCE},
   *     or {@code GEN_CONFLICT} when a balance changed under its version check
   * @throws com.jblink.ledger.common.exception.ResourceLockedException {@code GEN_RESOURCE_LOCKED}
   *     when the balance locks were not acquired in time; nothing was persisted
   */
  default Transaction record(NewTransaction transaction) {
    return submit(transaction).transaction();
  }

  /**
   * {@link #record}, telling a fresh write from an idempotent replay (03 §3.1, D-13). With {@code
   * ledger.transaction.idempotent-replay} on, a request whose reference is already stored with the
   * same fingerprint returns that row as it is now, {@link RecordedTransaction#replayed()}, and
   * writes nothing.
   *
   * @throws com.jblink.ledger.common.exception.IdempotencyMismatchException {@code
   *     TXN_IDEMPOTENCY_MISMATCH} when the stored row's fingerprint differs or is missing
   */
  RecordedTransaction submit(NewTransaction transaction);
}
