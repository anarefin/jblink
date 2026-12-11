package com.jblink.ledger.service.impl;

import com.jblink.ledger.persistence.entity.BalanceEntity;
import com.jblink.ledger.service.domain.BalanceSnapshot;
import com.jblink.ledger.service.model.BalanceMonitor;
import java.math.BigInteger;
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
 * MonitorEvents} monitor evaluations and alerts; {@link IdentityEvents}; {@link LineageEvents}
 * lineage and shadow work). The ledger's own events go to the {@link LedgerEventSink} (jledger
 * ticket 03 removed their {@code WEBHOOK} outbox rows); internal work stays on the outbox.
 */
@Component
@Transactional(propagation = Propagation.MANDATORY)
public class LedgerEvents {

  /** The payload key naming an event. */
  static final String EVENT = OutboxWrites.EVENT;

  private final TransactionEvents transactions;
  private final MonitorEvents monitors;
  private final IdentityEvents identities;
  private final LineageEvents lineage;

  LedgerEvents(
      TransactionEvents transactions,
      MonitorEvents monitors,
      IdentityEvents identities,
      LineageEvents lineage) {
    this.transactions = transactions;
    this.monitors = monitors;
    this.identities = identities;
    this.lineage = lineage;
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

  /** {@code balance.created}, including an indicator balance created on the fly. */
  public void balanceCreated(String balanceId) {
    transactions.balanceCreated(balanceId);
  }

  /** {@code ledger.created}. */
  public void ledgerCreated(String ledgerId) {
    transactions.ledgerCreated(ledgerId);
  }

  /** {@code identity.created} (ticket 29). */
  public void identityCreated(String identityId) {
    identities.created(identityId);
  }

  /** See {@link LineageEvents#lineage}. */
  public @Nullable Long lineage(
      PreparedTransaction row, BalanceEntity source, BalanceEntity destination) {
    return lineage.lineage(row, source, destination);
  }

  /** See {@link LineageEvents#shadowWork}. */
  public @Nullable Long shadowWork(
      PreparedTransaction leg,
      PreparedTransaction child,
      boolean commit,
      BigInteger amount,
      boolean settlesRest,
      BalanceEntity source,
      BalanceEntity destination) {
    return lineage.shadowWork(leg, child, commit, amount, settlesRest, source, destination);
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
