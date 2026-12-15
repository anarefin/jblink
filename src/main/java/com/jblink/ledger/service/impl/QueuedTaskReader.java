package com.jblink.ledger.service.impl;

import com.jblink.ledger.common.enums.TransactionStatus;
import com.jblink.ledger.persistence.entity.TransactionEntity;
import com.jblink.ledger.persistence.repository.ProcessedPredicate;
import com.jblink.ledger.persistence.repository.TransactionRepository;
import java.util.Optional;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 04 §3.3 step 2 in a read-only transaction: the QUEUED parent a task names, and whether it already
 * has a terminal child. The apply itself runs in {@link TransactionWriter} under the balance lock,
 * where the copy's reference is checked again (CG-2).
 */
@Service
@Transactional(readOnly = true)
public class QueuedTaskReader {

  /**
   * A child in one of these means the parent is done (03 §9, CG-2): the one rule of {@link
   * ProcessedPredicate}, shared with coalescing, the hot-pair lane and recovery.
   */
  static final Set<TransactionStatus> TERMINAL = ProcessedPredicate.TERMINAL_CHILD_STATUSES;

  /**
   * The parent as stored, and whether it is already processed.
   *
   * @param processed a terminal child exists
   */
  public record QueuedWork(TransactionEntity parent, boolean processed) {}

  private final TransactionRepository transactions;

  public QueuedTaskReader(TransactionRepository transactions) {
    this.transactions = transactions;
  }

  /** The parent {@code parentTransactionId}, if it exists. */
  public Optional<QueuedWork> load(String parentTransactionId) {
    return transactions
        .findByTransactionId(parentTransactionId)
        .map(parent ->
            new QueuedWork(
                parent,
                transactions.existsByParentTransactionAndStatusIn(parentTransactionId, TERMINAL)));
  }
}
