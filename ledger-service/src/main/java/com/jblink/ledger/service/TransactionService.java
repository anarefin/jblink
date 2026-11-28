package com.jblink.ledger.service;

import com.jblink.ledger.service.model.NewTransaction;
import com.jblink.ledger.service.model.RecordedTransaction;
import com.jblink.ledger.service.model.Transaction;

/**
 * Transactions of the bound tenant (03, 05 §5), a port of Blnk {@code transaction_queue.go} and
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
  Transaction record(NewTransaction transaction);

  /**
   * {@link #record}, telling a new row from an idempotent replay (D-13). Without {@code skip_queue}
   * the QUEUED parent and its ENQUEUE outbox event are committed together before this returns, and
   * a worker applies the transfer later (03 §3 step 6, TE-1). A repeated reference with the same
   * request fingerprint returns the stored row, replayed, and writes nothing.
   *
   * @throws com.jblink.ledger.common.exception.IdempotencyMismatchException {@code
   *     TXN_IDEMPOTENCY_MISMATCH} when the reference is stored with a different fingerprint
   */
  RecordedTransaction recordOrReplay(NewTransaction transaction);
}
