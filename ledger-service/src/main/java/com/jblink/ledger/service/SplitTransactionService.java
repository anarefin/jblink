package com.jblink.ledger.service;

import com.jblink.ledger.service.model.NewSplitTransaction;
import com.jblink.ledger.service.model.SplitTransaction;

/**
 * Split transactions of the bound tenant (03 §5), a port of Blnk {@code SplitTransactionPrecise}
 * and the {@code skip_queue} branch of {@code processTxns}. Queued splits arrive with ticket 13.
 */
public interface SplitTransactionService {

  /**
   * Splits the transaction into one leg per balance ({@code <ref>_1}, {@code <ref>_2}, ...) and
   * applies each leg in order as a sync transaction under its own locks. Only the legs are stored;
   * a zero-amount leg is dropped. The original comes back APPLIED.
   *
   * @throws com.jblink.ledger.common.exception.ValidationException {@code TXN_INVALID_DISTRIBUTION}
   *     when the distributions cannot be allocated, or any error of {@link
   *     TransactionService#record} for the first leg that fails; earlier legs stay applied (atomic
   *     rollback is ticket 23)
   */
  SplitTransaction record(NewSplitTransaction transaction);
}
