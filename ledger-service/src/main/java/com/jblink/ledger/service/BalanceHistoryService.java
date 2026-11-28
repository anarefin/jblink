package com.jblink.ledger.service;

import com.jblink.ledger.service.model.BalanceAtTime;
import java.time.Instant;

/**
 * Balance at a past instant (03 §12; Jblink {@code balance.go GetBalanceAtTime:678}), counting
 * backdated transactions by their {@code effective_date}.
 */
public interface BalanceHistoryService {

  /**
   * The credit, debit and net balance of {@code balanceId} at {@code timestamp}: replayed from zero
   * when {@code fromSource} or when no usable snapshot exists at or before it, otherwise from the
   * latest such snapshot.
   *
   * @throws com.jblink.ledger.common.exception.NotFoundException {@code BAL_NOT_FOUND}
   */
  BalanceAtTime balanceAt(String balanceId, Instant timestamp, boolean fromSource);
}
