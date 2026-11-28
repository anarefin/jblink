package com.jblink.ledger.persistence.repository;

import jakarta.persistence.EntityManager;
import java.util.List;
import org.hibernate.Session;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Repository;

/**
 * The reads behind bulk rollback (03 §11 BK-4; Blnk {@code GetRefundableTransactionsByParentID},
 * {@code GetInflightTransactionsByParentID}), as native SQL under RLS, matched on the server-set
 * {@code parent_transaction} column only: every item of a batch, in request order, with the status
 * of its queue copy when the item was queued.
 */
@Repository
public class BulkBatchRepository {

  static final String ITEMS =
      """
      SELECT i.transaction_id, i.status,
             (SELECT c.status FROM ledger.transactions c
              WHERE c.parent_transaction = i.transaction_id AND c.reference = i.reference || '_q'
              LIMIT 1) AS copy_status
      FROM ledger.transactions i
      WHERE i.parent_transaction = :batch
      ORDER BY i.created_at, i.id
      """;

  /**
   * One item of a batch.
   *
   * @param status the item row's status
   * @param copyStatus the status of its {@code <ref>_q} copy, if a worker wrote one
   */
  public record Item(String transactionId, String status, @Nullable String copyStatus) {}

  private final EntityManager entityManager;

  public BulkBatchRepository(EntityManager entityManager) {
    this.entityManager = entityManager;
  }

  /** The items of {@code batchId}, oldest first; empty when it has none in the bound tenant. */
  public List<Item> items(String batchId) {
    List<Object[]> rows =
        entityManager
            .unwrap(Session.class)
            .createNativeQuery(ITEMS, Object[].class)
            .setParameter("batch", batchId)
            .getResultList();
    return rows.stream()
        .map(r -> new Item((String) r[0], (String) r[1], (String) r[2]))
        .toList();
  }
}
