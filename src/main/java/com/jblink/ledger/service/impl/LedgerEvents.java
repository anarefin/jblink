package com.jblink.ledger.service.impl;

import com.jblink.ledger.service.domain.BalanceSnapshot;
import com.jblink.ledger.service.model.Balance;
import com.jblink.ledger.service.model.BalanceMonitor;
import com.jblink.ledger.service.model.Ledger;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * The one collaborator the commit points call for their events (D-2, CG-3, 04 §8): every event is
 * recorded in the transaction of the change itself, so it exists if and only if the change commits.
 *
 * <p>A thin facade: each event family has its own bean, so a change to one never touches the others
 * ({@link TransactionEvents} events of transactions, ledgers, balances and metadata; {@link
 * MonitorEvents} monitor evaluations and alerts). The ledger's own events go to the {@link
 * LedgerEventSink} (jledger ticket 03 removed their {@code WEBHOOK} outbox rows); internal work
 * stays on the outbox.
 */
@Component
@Transactional(propagation = Propagation.MANDATORY)
public class LedgerEvents {

  /** The payload key naming an event. */
  static final String EVENT = OutboxWrites.EVENT;

  private final TransactionEvents transactions;
  private final MonitorEvents monitors;

  LedgerEvents(TransactionEvents transactions, MonitorEvents monitors) {
    this.transactions = transactions;
    this.monitors = monitors;
  }

  /**
   * {@code transaction.<status>} for a row just written (applied, inflight, queued, scheduled,
   * ...).
   */
  public void transaction(PreparedTransaction row) {
    transactions.transactions(List.of(row));
  }

  /** {@link #transaction} for several rows written together. */
  public void transactions(List<PreparedTransaction> rows) {
    transactions.transactions(rows);
  }

  /** {@code transaction.rejected} of a rejected queue copy, with the copy as committed. */
  public void transactionRejected(PreparedTransaction copy) {
    transactions.rejected(copy);
  }

  /** {@code balance.created}, with the balance as created (jledger 11). */
  public void balanceCreated(Balance balance) {
    transactions.balanceCreated(balance);
  }

  /** {@code ledger.created}, with the ledger as created (jledger 11). */
  public void ledgerCreated(Ledger ledger) {
    transactions.ledgerCreated(ledger);
  }

  /** See {@link MonitorEvents#evaluations}. */
  public List<Long> monitorEvaluations(
      @Nullable String transactionId, List<BalanceSnapshot> balances) {
    return monitors.evaluations(transactionId, balances);
  }

  /** See {@link MonitorEvents#alert}. */
  public void balanceMonitor(BalanceMonitor monitor, BalanceSnapshot balance) {
    monitors.alert(monitor, balance);
  }
}
