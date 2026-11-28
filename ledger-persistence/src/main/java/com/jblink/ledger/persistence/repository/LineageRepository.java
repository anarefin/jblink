package com.jblink.ledger.persistence.repository;

import com.jblink.ledger.persistence.entity.LineageMappingRow;
import com.jblink.ledger.persistence.entity.TransactionEntity;
import jakarta.persistence.EntityManager;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.hibernate.Session;
import org.springframework.stereotype.Repository;

/**
 * Fund-lineage storage of the bound tenant (02 §2.14, 08 §6), a port of Jblink {@code
 * database/lineage.go} ({@code UpsertLineageMapping}, {@code GetLineageMappings}, {@code
 * HasPendingCreditOutbox}). Rows of other tenants are invisible under RLS.
 */
@Repository
public class LineageRepository {

  static final String UPSERT =
      """
      INSERT INTO ledger.lineage_mappings
        (balance_id, provider, shadow_balance_id, aggregate_balance_id, identity_id)
      VALUES (:balance, :provider, :shadow, :aggregate, :identity)
      ON CONFLICT (balance_id, provider) DO UPDATE SET
        shadow_balance_id = EXCLUDED.shadow_balance_id,
        aggregate_balance_id = EXCLUDED.aggregate_balance_id
      """;

  static final String MAPPINGS =
      "SELECT balance_id, provider, shadow_balance_id, aggregate_balance_id, identity_id,"
          + " created_at FROM ledger.lineage_mappings WHERE balance_id = ? ORDER BY created_at, id";

  static final String EARLIER_UNFINISHED =
      """
      SELECT EXISTS (SELECT 1 FROM ledger.outbox_events
        WHERE event_type = 'LINEAGE' AND status IN ('pending', 'processing') AND id < :id
          AND (payload->>'source_balance_id' = :balance
            OR payload->>'destination_balance_id' = :balance))
      """;

  /**
   * Ticket 38: the rows whose server-owned {@code _shadow_for} names a transaction (indexed), in
   * posting order: its shadow, release and receive transactions and their commit or void children.
   */
  static final String SHADOW_TRANSACTIONS =
      """
      SELECT * FROM ledger.transactions WHERE meta_data->>'_shadow_for' = :id
      ORDER BY created_at, transaction_id
      """;

  /** Ticket 38: the inflight shadows of a parent, themselves (no parent of their own). */
  static final String INFLIGHT_SHADOWS =
      """
      SELECT * FROM ledger.transactions
      WHERE meta_data->>'_shadow_for' = :id AND status = 'INFLIGHT' AND parent_transaction IS NULL
      ORDER BY created_at, transaction_id
      """;

  static final String COMMITTED_EXCEPT =
      """
      SELECT COALESCE(SUM(precise_amount), 0) FROM ledger.transactions
      WHERE parent_transaction = :id AND status = 'APPLIED' AND reference <> :reference
      """;

  static final String EVENT_STATUS =
      """
      SELECT status FROM ledger.outbox_events WHERE event_type = 'LINEAGE' AND dedup_key = :key
      ORDER BY id DESC LIMIT 1
      """;

  private final EntityManager entityManager;

  public LineageRepository(EntityManager entityManager) {
    this.entityManager = entityManager;
  }

  /**
   * Records that {@code balanceId} holds {@code provider}'s funds; a repeat keeps the row and its
   * {@code created_at} (the FIFO / LIFO order) and refreshes the shadow and aggregate ids.
   */
  public void upsertMapping(
      String balanceId,
      String provider,
      String shadowBalanceId,
      String aggregateBalanceId,
      String identityId) {
    entityManager
        .createNativeQuery(UPSERT)
        .setParameter("balance", balanceId)
        .setParameter("provider", provider)
        .setParameter("shadow", shadowBalanceId)
        .setParameter("aggregate", aggregateBalanceId)
        .setParameter("identity", identityId)
        .executeUpdate();
  }

  /** The providers of {@code balanceId}, oldest first. */
  public List<LineageMappingRow> mappings(String balanceId) {
    return entityManager
        .unwrap(Session.class)
        .doReturningWork(connection -> {
          try (PreparedStatement ps = connection.prepareStatement(MAPPINGS)) {
            ps.setString(1, balanceId);
            try (ResultSet rs = ps.executeQuery()) {
              List<LineageMappingRow> rows = new ArrayList<>();
              while (rs.next()) {
                rows.add(
                    new LineageMappingRow(
                        rs.getString(1),
                        rs.getString(2),
                        rs.getString(3),
                        rs.getString(4),
                        rs.getString(5),
                        rs.getObject(6, OffsetDateTime.class).toInstant()));
              }
              return List.copyOf(rows);
            }
          }
        });
  }

  /**
   * Whether a {@code LINEAGE} event older than {@code eventId} that names {@code balanceId} as its
   * source or destination is still undelivered (parked {@code failed} events do not count).
   */
  public boolean hasEarlierUnfinished(long eventId, String balanceId) {
    Object result =
        entityManager
            .createNativeQuery(EARLIER_UNFINISHED)
            .setParameter("id", eventId)
            .setParameter("balance", balanceId)
            .getSingleResult();
    return Boolean.TRUE.equals(result);
  }

  /** Ticket 38: every row whose {@code _shadow_for} is {@code transactionId}. */
  public List<TransactionEntity> shadowTransactions(String transactionId) {
    return entityManager
        .unwrap(Session.class)
        .createNativeQuery(SHADOW_TRANSACTIONS, TransactionEntity.class)
        .setParameter("id", transactionId)
        .getResultList();
  }

  /** Ticket 38: the INFLIGHT shadow rows of {@code transactionId}, not their children. */
  public List<TransactionEntity> inflightShadows(String transactionId) {
    return entityManager
        .unwrap(Session.class)
        .createNativeQuery(INFLIGHT_SHADOWS, TransactionEntity.class)
        .setParameter("id", transactionId)
        .getResultList();
  }

  /**
   * Σ {@code precise_amount} of the APPLIED children of {@code shadowId} other than the one under
   * {@code reference}.
   */
  public BigInteger committedExcept(String shadowId, String reference) {
    Object sum =
        entityManager
            .createNativeQuery(COMMITTED_EXCEPT)
            .setParameter("id", shadowId)
            .setParameter("reference", reference)
            .getSingleResult();
    if (sum instanceof BigInteger i) {
      return i;
    }
    return sum instanceof BigDecimal d
        ? d.toBigIntegerExact()
        : new BigDecimal(String.valueOf(sum)).toBigIntegerExact();
  }

  /** The status of the newest {@code LINEAGE} event under {@code dedupKey}, if one is stored. */
  public Optional<String> eventStatus(String dedupKey) {
    List<?> rows =
        entityManager.createNativeQuery(EVENT_STATUS).setParameter("key", dedupKey).getResultList();
    return rows.isEmpty() ? Optional.empty() : Optional.of(String.valueOf(rows.getFirst()));
  }
}
