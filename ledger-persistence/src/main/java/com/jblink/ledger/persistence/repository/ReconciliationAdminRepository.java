package com.jblink.ledger.persistence.repository;

import com.jblink.ledger.persistence.config.AdminDatabase;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * The worker's cross-tenant view of unfinished reconciliation runs (08 §5.4), over the {@code
 * ledger_admin} pool: runs are found here, then processed under their own tenant. Callers run
 * inside {@link AdminDatabase#TRANSACTION_MANAGER} transactions.
 */
@Repository
public class ReconciliationAdminRepository {

  /** An unfinished run and its tenant. */
  public record OpenRun(String tenantId, String reconciliationId) {}

  private final JdbcClient jdbc;

  public ReconciliationAdminRepository(AdminDatabase adminDatabase) {
    this.jdbc = JdbcClient.create(adminDatabase.dataSource());
  }

  /** Up to {@code limit} runs still {@code started} or {@code in_progress}, oldest first. */
  public List<OpenRun> open(int limit) {
    return jdbc.sql(
            "SELECT tenant_id, reconciliation_id FROM ledger.reconciliations"
                + " WHERE status IN ('started', 'in_progress') ORDER BY id LIMIT ?")
        .param(limit)
        .query((rs, n) -> new OpenRun(rs.getString(1), rs.getString(2)))
        .list();
  }
}
