package com.jblink.ledger.persistence.repository;

import com.jblink.ledger.common.enums.TransactionStatus;
import java.util.Collections;
import java.util.EnumSet;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * The one rule for "this queued parent has been processed" (hot-accounts spec §2, 03 §9, CG-2): a
 * <em>terminal</em> child exists, one in APPLIED, INFLIGHT, REJECTED or VOID (its queue copy). A
 * child in any other status, such as a still-QUEUED refund queued behind its original (ticket 22),
 * does not make the parent processed.
 *
 * <p>Every reader of the queued backlog uses this rule: the worker's processed check, coalescing
 * siblings, the hot-pair lane's pending count, stuck-transaction recovery, the overdue sweeper and
 * the pending quota.
 */
public final class ProcessedPredicate {

  /** The child statuses that mean the parent is processed. */
  public static final Set<TransactionStatus> TERMINAL_CHILD_STATUSES =
      Collections.unmodifiableSet(
          EnumSet.of(
              TransactionStatus.APPLIED,
              TransactionStatus.INFLIGHT,
              TransactionStatus.REJECTED,
              TransactionStatus.VOID));

  /**
   * SQL true when the row aliased {@code t} (of {@code ledger.transactions}) has no terminal child.
   */
  public static final String NOT_PROCESSED_SQL =
      """
      NOT EXISTS (
          SELECT 1 FROM ledger.transactions child
          WHERE child.parent_transaction = t.transaction_id
            AND child.status IN (%s))\
      """
          .formatted(
              TERMINAL_CHILD_STATUSES.stream()
                  .map(s -> "'" + s.name() + "'")
                  .collect(Collectors.joining(", ")));

  private ProcessedPredicate() {}
}
