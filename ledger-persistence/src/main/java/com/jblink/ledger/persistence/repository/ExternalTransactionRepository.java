package com.jblink.ledger.persistence.repository;

import com.jblink.ledger.persistence.entity.ExternalTransactionRow;
import jakarta.persistence.EntityManager;
import java.sql.PreparedStatement;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import org.hibernate.Session;
import org.springframework.stereotype.Repository;

/**
 * External statement rows (02 §2.13, 08 §5.1) of the bound tenant, a port of Jblink {@code
 * database/reconciliation.go} {@code RecordExternalTransaction}. Writes are JDBC batches on the
 * caller's transaction connection, so an upload's rows commit or roll back together; the tenant
 * comes from {@code app.tenant_id} (the column default) and RLS checks it.
 */
@Repository
public class ExternalTransactionRepository {

  static final String INSERT =
      "INSERT INTO ledger.external_transactions"
          + " (upload_id, id, amount, reference, currency, description, date, source)"
          + " VALUES (?, ?, ?, ?, ?, ?, ?, ?)";

  private final EntityManager entityManager;

  public ExternalTransactionRepository(EntityManager entityManager) {
    this.entityManager = entityManager;
  }

  /**
   * Inserts {@code rows} under {@code uploadId} as one JDBC batch; returns the number inserted. A
   * statement id already used in the same upload violates {@code external_transactions_pkey}.
   */
  public int insert(String uploadId, String source, List<ExternalTransactionRow> rows) {
    if (rows.isEmpty()) {
      return 0;
    }
    return entityManager
        .unwrap(Session.class)
        .doReturningWork(connection -> {
          try (PreparedStatement ps = connection.prepareStatement(INSERT)) {
            for (ExternalTransactionRow row : rows) {
              ps.setString(1, uploadId);
              ps.setString(2, row.id());
              ps.setBigDecimal(3, row.amount());
              ps.setString(4, row.reference());
              ps.setString(5, row.currency());
              ps.setString(6, row.description());
              ps.setObject(7, OffsetDateTime.ofInstant(row.date(), ZoneOffset.UTC));
              ps.setString(8, source);
              ps.addBatch();
            }
            ps.executeBatch();
            return rows.size();
          }
        });
  }

  /** The number of rows stored under {@code uploadId}. */
  public long countByUpload(String uploadId) {
    Object count =
        entityManager
            .createNativeQuery(
                "SELECT count(*) FROM ledger.external_transactions WHERE upload_id = :uploadId")
            .setParameter("uploadId", uploadId)
            .getSingleResult();
    return ((Number) count).longValue();
  }
}
