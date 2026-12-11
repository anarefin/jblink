package com.jblink.ledger.service;

import com.jblink.ledger.service.model.Transaction;

/**
 * Linked reversals of the bound tenant (jledger 06, Q4, D-106): the only way to correct committed
 * money.
 */
public interface ReversalService {

  /**
   * Posts, at once, the opposite of the APPLIED transaction {@code transactionId}: source and
   * destination swapped, the same amount and currency, {@code parent_transaction} = the original
   * and {@code meta_data.reversal_of} = its id. A transaction is reversed at most once, also under
   * concurrent requests, and never after a refund.
   *
   * @return the reversal, APPLIED
   * @throws com.jblink.ledger.common.exception.NotFoundException {@code TXN_NOT_FOUND}
   * @throws com.jblink.ledger.common.exception.ValidationException {@code
   *     TXN_INVALID_STATUS_ACTION} when the target is not APPLIED, is itself a reversal, or is a
   *     split or bulk parent
   * @throws com.jblink.ledger.common.exception.ConflictException {@code TXN_ALREADY_REVERSED}
   * @throws com.jblink.ledger.common.exception.ResourceLockedException {@code GEN_RESOURCE_LOCKED}
   */
  Transaction reverse(String transactionId);
}
