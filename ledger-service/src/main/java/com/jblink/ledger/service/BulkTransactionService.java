package com.jblink.ledger.service;

import com.jblink.ledger.service.model.BulkResult;
import com.jblink.ledger.service.model.NewBulkTransaction;

/**
 * {@code POST /transactions/bulk} for the bound tenant (03 §11), a port of Jblink {@code
 * transaction_bulk.go}. Idempotent replay (D-13) does not apply: a batch keeps its {@code batch_id}
 * semantics, and a repeated item reference fails that item.
 */
public interface BulkTransactionService {

  /**
   * Records every item under a new {@code bulk_<uuid>} batch id (BK-1, BK-2).
   *
   * <ul>
   *   <li>Without {@code run_async} the items are processed serially in request order (BK-3). The
   *       first item that fails stops the batch: an atomic batch is rolled back (BK-4, APPLIED
   *       items refunded and INFLIGHT items voided), a non-atomic one keeps the earlier items
   *       (BK-5); the result then carries {@link BulkResult#failure()}.
   *   <li>With {@code run_async} the batch runs in the background and its outcome is written as a
   *       {@code bulk_transaction.*} webhook outbox row (BK-6); the result is {@code processing}.
   * </ul>
   *
   * @throws com.jblink.ledger.common.exception.ValidationException {@code TXN_BULK_EMPTY}, {@code
   *     TXN_BULK_LIMIT_EXCEEDED}; nothing is written
   * @throws com.jblink.ledger.common.exception.RateLimitedException {@code GEN_RATE_LIMITED} when
   *     the node already runs its maximum of async batches
   */
  BulkResult submit(NewBulkTransaction request);
}
