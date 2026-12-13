package com.jblink.ledger.persistence.repository;

import com.jblink.ledger.persistence.entity.TransactionEntity;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.json.JsonMapper;

/**
 * Queued work Redis may have lost (04 §5, §6, §7; 07 §3):
 *
 * <ul>
 *   <li>stuck QUEUED parents not yet processed, oldest first (port of Jblink {@code
 *       database/transaction_recovery.go GetStuckQueuedTransactions});
 *   <li>overdue SCHEDULED parents not yet processed, for the sweeper;
 *   <li>the QUEUED rows not yet processed, counted up to a cap (the enqueue quota);
 *   <li>a metadata-only merge on one row, which the immutability trigger allows (TXN-1).
 * </ul>
 *
 * "Not yet processed" is the one rule of {@link ProcessedPredicate}: no terminal child. A parent
 * whose only child is not terminal (a refund still queued behind it) is still recovered. Cut-offs
 * come from the caller's clock (10 §3), not the database's.
 */
@Repository
public class QueueRecoveryRepository {

  private static final String NOT_PROCESSED = ProcessedPredicate.NOT_PROCESSED_SQL;

  static final String STUCK_QUEUED =
      """
      SELECT t.* FROM ledger.transactions t
      WHERE t.status = 'QUEUED' AND t.created_at < :cutoff AND %s
      ORDER BY t.created_at, t.id LIMIT :limit\
      """
          .formatted(NOT_PROCESSED);

  /**
   * The partition key is the aggregate of the row's last ENQUEUE event (a refund is enqueued behind
   * its original, on the original's source; ticket 22), else the row's own source.
   */
  static final String OVERDUE_SCHEDULED =
      """
      SELECT t.transaction_id, COALESCE(
          (SELECT o.aggregate_id FROM ledger.outbox_events o
           WHERE o.event_type = 'ENQUEUE'
             AND o.payload->>'parent_transaction_id' = t.transaction_id
           ORDER BY o.id DESC LIMIT 1),
          t.source) AS partition_key
      FROM ledger.transactions t
      WHERE t.status = 'SCHEDULED' AND t.scheduled_for < :cutoff AND t.source IS NOT NULL AND %s
      ORDER BY t.scheduled_for, t.id LIMIT :limit\
      """
          .formatted(NOT_PROCESSED);

  static final String PENDING_QUEUED =
      """
      SELECT count(*) FROM (
          SELECT 1 FROM ledger.transactions t WHERE t.status = 'QUEUED' AND %s LIMIT :cap) p\
      """
          .formatted(NOT_PROCESSED);

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private final EntityManager entityManager;

  public QueueRecoveryRepository(EntityManager entityManager) {
    this.entityManager = entityManager;
  }

  /**
   * Up to {@code limit} QUEUED rows created before {@code cutoff} not yet processed, oldest first.
   */
  public List<TransactionEntity> findStuckQueued(Instant cutoff, int limit) {
    return rows(STUCK_QUEUED, cutoff, limit);
  }

  /**
   * Up to {@code limit} SCHEDULED rows whose {@code scheduled_for} is before {@code cutoff} and
   * that are not yet processed, earliest first, each as {@code [transaction_id, partition_key]}.
   */
  @SuppressWarnings("unchecked")
  public List<Object[]> findOverdueScheduled(Instant cutoff, int limit) {
    return entityManager
        .createNativeQuery(OVERDUE_SCHEDULED)
        .setParameter("cutoff", OffsetDateTime.ofInstant(cutoff, ZoneOffset.UTC))
        .setParameter("limit", limit)
        .getResultList();
  }

  /** The QUEUED rows not yet processed, counting no further than {@code cap}. */
  public long countPendingQueued(int cap) {
    return ((Number)
            entityManager
                .createNativeQuery(PENDING_QUEUED)
                .setParameter("cap", cap)
                .getSingleResult())
        .longValue();
  }

  /**
   * Merges {@code patch} into the {@code meta_data} of {@code transactionId} only (not its
   * children). Returns the rows changed, 0 or 1.
   */
  public int mergeMetadata(String transactionId, Map<String, Object> patch) {
    return entityManager
        .createNativeQuery(
            "UPDATE ledger.transactions SET meta_data = (CASE WHEN jsonb_typeof(meta_data) ="
                + " 'object' THEN meta_data ELSE CAST('{}' AS jsonb) END) || CAST(:patch AS"
                + " jsonb) WHERE transaction_id = :id")
        .setParameter("patch", JSON.writeValueAsString(patch))
        .setParameter("id", transactionId)
        .executeUpdate();
  }

  @SuppressWarnings("unchecked")
  private List<TransactionEntity> rows(String sql, Instant cutoff, int limit) {
    return entityManager
        .createNativeQuery(sql, TransactionEntity.class)
        .setParameter("cutoff", OffsetDateTime.ofInstant(cutoff, ZoneOffset.UTC))
        .setParameter("limit", limit)
        .getResultList();
  }
}
