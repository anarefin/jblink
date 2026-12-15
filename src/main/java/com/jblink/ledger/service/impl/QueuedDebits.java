package com.jblink.ledger.service.impl;

import com.jblink.ledger.persistence.repository.QueuedAmountsRepository;
import com.jblink.ledger.service.config.QueuedChecksProperties;
import com.jblink.ledger.service.domain.QueuedDebitRule;
import com.jblink.ledger.service.model.QueuedAmounts;
import java.math.BigInteger;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * The {@code queued_debit} term of the funds check (03 §6, §9; D-14). Called by {@link
 * TransactionWriter} inside the balance lock and its database transaction, so the sum is read under
 * the same lock that the worker takes to apply a queued debit. The sync path always subtracts it;
 * the worker only when {@code ledger.transaction.enable-queued-checks} is on, and then never counts
 * the parent it is applying.
 */
@Component
@Transactional(propagation = Propagation.MANDATORY)
public class QueuedDebits {

  private final QueuedAmountsRepository repository;
  private final QueuedChecksProperties properties;

  public QueuedDebits(QueuedAmountsRepository repository, QueuedChecksProperties properties) {
    this.repository = repository;
    this.properties = properties;
  }

  /** What the funds check of {@code t} subtracts on {@code path}; zero when it does not apply. */
  public BigInteger forFundsCheck(PreparedTransaction t, TransactionApplier.Path path) {
    boolean worker = path == TransactionApplier.Path.WORKER;
    if (!QueuedDebitRule.applies(
        !worker,
        worker && properties.enableQueuedChecks(),
        t.allowOverdraft(),
        t.overdraftLimit())) {
      return BigInteger.ZERO;
    }
    String parent = t.parentTransaction();
    String excluded = worker && parent != null ? parent : "";
    return QueuedAmounts.parseAmount(repository.queuedDebit(t.source(), excluded), "debit");
  }

  /**
   * Whether the worker's funds check of {@code t} subtracts queued debits (a coalesced batch,
   * ticket 19, which then computes the term itself from {@link #pendingDebit}).
   */
  public boolean appliesOnWorker(PreparedTransaction t) {
    return QueuedDebitRule.applies(
        false, properties.enableQueuedChecks(), t.allowOverdraft(), t.overdraftLimit());
  }

  /** {@code queued_debit} of {@code balanceId} with nothing excluded. */
  public BigInteger pendingDebit(String balanceId) {
    return QueuedAmounts.parseAmount(repository.queuedDebit(balanceId, ""), "debit");
  }

  /** {@code queued_debit} and {@code queued_credit} of {@code balanceId} (05 §3 with_queued). */
  public QueuedAmounts amounts(String balanceId) {
    QueuedAmountsRepository.QueuedSums sums = repository.sums(balanceId);
    return QueuedAmounts.parse(sums.queuedDebit(), sums.queuedCredit());
  }
}
