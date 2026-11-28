package com.jblink.ledger.service.impl;

import com.jblink.ledger.persistence.entity.BalanceEntity;
import com.jblink.ledger.service.domain.BalanceSnapshot;
import com.jblink.ledger.service.model.BalanceMonitor;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * The one collaborator the commit points call for their outbox events (D-2, CG-3, 04 §8): every row
 * is written in the transaction of the change itself, so the event exists if and only if the change
 * commits, and is announced for the after-commit fast path.
 *
 * <p>A thin facade: each event family has its own bean, so a change to one never touches the others
 * ({@link TransactionEvents} webhooks of transactions, ledgers, balances and metadata; {@link
 * HookEvents} post-transaction hook calls; {@link MonitorEvents} monitor evaluations and alerts;
 * {@link IdentityEvents}; {@link LineageEvents} lineage and shadow work). Their aggregate types,
 * and with them the relay's ordering, are unchanged.
 */
@Component
@Transactional(propagation = Propagation.MANDATORY)
public class LedgerEvents {

  /** The payload key naming a webhook's event. */
  static final String EVENT = OutboxWrites.EVENT;

  private final TransactionEvents transactions;
  private final HookEvents hooks;
  private final MonitorEvents monitors;
  private final IdentityEvents identities;
  private final LineageEvents lineage;

  LedgerEvents(
      TransactionEvents transactions,
      HookEvents hooks,
      MonitorEvents monitors,
      IdentityEvents identities,
      LineageEvents lineage) {
    this.transactions = transactions;
    this.hooks = hooks;
    this.monitors = monitors;
    this.identities = identities;
    this.lineage = lineage;
  }

  /**
   * {@code transaction.<status>} for a row just written (applied, inflight, queued, scheduled,
   * ...), and its post-transaction hook calls. Returns the outbox id.
   */
  public long transaction(PreparedTransaction row) {
    long id = transactions.transactions(List.of(row)).getFirst();
    hooks.postTransaction(List.of(row));
    return id;
  }

  /** {@link #transaction} for several rows written together; one fast-path publish. */
  public List<Long> transactions(List<PreparedTransaction> rows) {
    if (rows.isEmpty()) {
      return List.of();
    }
    List<Long> written = new ArrayList<>(transactions.transactions(rows));
    hooks.postTransaction(rows);
    return written;
  }

  /** See {@link HookEvents#postTransaction}. */
  public List<Long> postTransactionHooks(List<PreparedTransaction> rows) {
    return hooks.postTransaction(rows);
  }

  /** {@code balance.created}, including an indicator balance created on the fly. */
  public long balanceCreated(String balanceId) {
    return transactions.balanceCreated(balanceId);
  }

  /** {@code ledger.created}. */
  public long ledgerCreated(String ledgerId) {
    return transactions.ledgerCreated(ledgerId);
  }

  /** {@code identity.created} (ticket 29). */
  public long identityCreated(String identityId) {
    return identities.created(identityId);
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
  public long balanceMonitor(BalanceMonitor monitor, BalanceSnapshot balance) {
    return monitors.alert(monitor, balance);
  }
}
