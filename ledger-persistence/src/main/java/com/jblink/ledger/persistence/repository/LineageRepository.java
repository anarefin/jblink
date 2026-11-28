package com.jblink.ledger.persistence.repository;

import com.jblink.ledger.persistence.entity.LineageMappingRow;
import jakarta.persistence.EntityManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import org.hibernate.Session;
import org.springframework.stereotype.Repository;

/**
 * Fund-lineage storage of the bound tenant (02 §2.14, 08 §6), a port of Blnk {@code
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
}
