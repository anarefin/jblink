package com.jblink.ledger.service;

import com.jblink.ledger.service.model.NewSplitTransaction;
import com.jblink.ledger.service.model.SplitTransaction;

/**
 * Split transactions of the bound tenant (03 §5), a port of Jblink {@code SplitTransactionPrecise}
 * and {@code processTxns}: the {@code skip_queue} branch (ticket 10) and the queued one (ticket
 * 14).
 */
public interface SplitTransactionService {

  /**
   * Splits the transaction into one leg per balance ({@code <ref>_1}, {@code <ref>_2}, ...). Only
   * the legs are stored.
   *
   * <ul>
   *   <li>With {@code skip_queue}, each leg is applied in order as a sync transaction under its own
   *       locks, a zero-amount leg is dropped, and the original comes back APPLIED.
   *   <li>Otherwise every leg is stored QUEUED with its own enqueue event, all or none, on the
   *       partition of its own source; the worker writes each leg's {@code <ref>_<n>_q}. The
   *       original comes back QUEUED.
   * </ul>
   *
   * @throws com.jblink.ledger.common.exception.ValidationException {@code TXN_INVALID_DISTRIBUTION}
   *     when the distributions cannot be allocated, or any error of {@link
   *     TransactionService#record} for the first leg that fails; on the sync path earlier legs stay
   *     applied unless {@code atomic}, which refunds (or voids) them first; on the queued path
   *     nothing is stored
   */
  SplitTransaction record(NewSplitTransaction transaction);
}
