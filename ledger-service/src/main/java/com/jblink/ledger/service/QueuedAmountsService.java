package com.jblink.ledger.service;

import com.jblink.ledger.service.model.QueuedAmounts;

/**
 * A balance's pending queued sums for {@code GET /balances/{id}?with_queued=true} (05 §3, 03 §9),
 * computed on read in the bound tenant and never stored.
 */
public interface QueuedAmountsService {

  /**
   * {@code queued_debit} and {@code queued_credit} of {@code balanceId}.
   *
   * @throws com.jblink.ledger.common.exception.NotFoundException {@code BAL_NOT_FOUND}
   */
  QueuedAmounts queuedAmounts(String balanceId);
}
