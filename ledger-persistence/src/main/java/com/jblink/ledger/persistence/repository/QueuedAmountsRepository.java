package com.jblink.ledger.persistence.repository;

import jakarta.persistence.EntityManager;
import org.springframework.stereotype.Repository;

/**
 * The pending queued sums of a balance (03 §9; Jblink {@code database/transaction_queue.go
 * GetQueuedAmounts}), aggregated in SQL under RLS. A QUEUED row counts until it has a child in
 * APPLIED, REJECTED, VOID or INFLIGHT (its queue copy). Each sum is its own scan of the partial
 * {@code WHERE status = 'QUEUED'} source or destination index. Queued splits store only their legs,
 * so a split counts leg by leg. The sums come back as text, as in Jblink, and the caller parses
 * them.
 */
@Repository
public class QueuedAmountsRepository {

  private static final String NO_TERMINAL_CHILD =
      """
      NOT EXISTS (
          SELECT 1 FROM ledger.transactions child
          WHERE child.parent_transaction = t.transaction_id
            AND child.status IN ('APPLIED', 'REJECTED', 'VOID', 'INFLIGHT'))\
      """;

  static final String QUEUED_DEBIT =
      """
      (SELECT COALESCE(SUM(t.precise_amount), 0) FROM ledger.transactions t
       WHERE t.source = :balanceId AND t.status = 'QUEUED'
         AND t.transaction_id <> :excluded
         AND %s)\
      """
          .formatted(NO_TERMINAL_CHILD);

  static final String QUEUED_CREDIT =
      """
      (SELECT COALESCE(SUM(t.precise_amount), 0) FROM ledger.transactions t
       WHERE t.destination = :balanceId AND t.source <> :balanceId AND t.status = 'QUEUED'
         AND %s)\
      """
          .formatted(NO_TERMINAL_CHILD);

  static final String SUMS =
      "SELECT CAST(" + QUEUED_DEBIT + " AS text), CAST(" + QUEUED_CREDIT + " AS text)";

  static final String DEBIT_ONLY = "SELECT CAST(" + QUEUED_DEBIT + " AS text)";

  /** The two sums as text: {@code queued_debit}, {@code queued_credit}. */
  public record QueuedSums(String queuedDebit, String queuedCredit) {}

  private final EntityManager entityManager;

  public QueuedAmountsRepository(EntityManager entityManager) {
    this.entityManager = entityManager;
  }

  /** Both sums of {@code balanceId}; 0 when nothing is pending. */
  public QueuedSums sums(String balanceId) {
    Object[] row =
        (Object[])
            entityManager
                .createNativeQuery(SUMS)
                .setParameter("balanceId", balanceId)
                .setParameter("excluded", "")
                .getSingleResult();
    return new QueuedSums(String.valueOf(row[0]), String.valueOf(row[1]));
  }

  /**
   * {@code queued_debit} of {@code balanceId} without the row {@code excludedTransactionId} (the
   * parent a worker is applying, so it never counts against itself; {@code ""} excludes nothing).
   */
  public String queuedDebit(String balanceId, String excludedTransactionId) {
    return String.valueOf(
        entityManager
            .createNativeQuery(DEBIT_ONLY)
            .setParameter("balanceId", balanceId)
            .setParameter("excluded", excludedTransactionId)
            .getSingleResult());
  }
}
