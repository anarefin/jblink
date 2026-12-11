package com.jblink.ledger.service.impl;

import com.jblink.ledger.common.enums.TransactionStatus;
import com.jblink.ledger.common.exception.ConflictException;
import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.persistence.entity.TransactionEntity;
import com.jblink.ledger.persistence.repository.TransactionRepository;
import com.jblink.ledger.service.model.RejectionOutcome;
import com.jblink.ledger.service.model.TransactionTask;
import java.util.Optional;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The rejection's database transaction (03 §14, 04 §3.4): the REJECTED queue copy and its {@code
 * transaction.rejected} event, carrying the copy as committed (jledger 11), commit together or not
 * at all. Balances are not touched.
 */
@Service
@Transactional
public class QueuedRejectionWriter {

  /** The event name (08 §1). */
  public static final String EVENT = "transaction.rejected";

  private final TransactionRepository transactions;
  private final LedgerEvents events;

  QueuedRejectionWriter(TransactionRepository transactions, LedgerEvents events) {
    this.transactions = transactions;
    this.events = events;
  }

  /**
   * Rejects {@code task}'s parent in the bound tenant.
   *
   * @throws ConflictException {@code TXN_DUPLICATE_REFERENCE} when the copy's reference is taken
   */
  public RejectionOutcome reject(TransactionTask task, String reason) {
    Optional<TransactionEntity> stored =
        transactions.findByTransactionId(task.parentTransactionId());
    if (stored.isEmpty()) {
      return RejectionOutcome.notRejectable();
    }
    if (transactions.existsByParentTransactionAndStatusIn(
        task.parentTransactionId(), QueuedTaskReader.TERMINAL)) {
      return RejectionOutcome.alreadyProcessed();
    }
    PreparedTransaction parent = TransactionRows.toPrepared(stored.get());
    if (parent.status() != TransactionStatus.QUEUED
        && parent.status() != TransactionStatus.SCHEDULED) {
      return RejectionOutcome.notRejectable();
    }
    PreparedTransaction copy = QueueCopies.rejected(parent, task.transactionId(), reason);
    TransactionEntity saved;
    try {
      saved = transactions.saveAndFlush(TransactionRows.toEntity(copy));
    } catch (DataIntegrityViolationException e) {
      if (Constraints.violates(e, TransactionWriter.UQ_TXN_REFERENCE)) {
        throw new ConflictException(
            ErrorCode.TXN_DUPLICATE_REFERENCE,
            "reference %s has already been used".formatted(copy.reference()),
            null,
            e);
      }
      throw e;
    }
    events.transactionRejected(copy);
    return RejectionOutcome.rejected(TransactionRows.toModel(saved, false));
  }
}
