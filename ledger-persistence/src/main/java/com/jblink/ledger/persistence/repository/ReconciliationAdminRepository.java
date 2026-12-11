package com.jblink.ledger.persistence.repository;

import java.util.List;
import java.util.Objects;
import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * The worker's view of unfinished reconciliation runs (08 §5.4), as plain JDBC over the application
 * datasource: runs are found here, then processed one by one. Callers run inside the application's
 * transactions, which the JDBC statements join.
 */
@Repository
public class ReconciliationAdminRepository {

  private final JdbcClient jdbc;

  public ReconciliationAdminRepository(DataSource dataSource) {
    this.jdbc = JdbcClient.create(dataSource);
  }

  /**
   * The ids of up to {@code limit} runs still {@code started} or {@code in_progress}, oldest first.
   */
  public List<String> open(int limit) {
    return jdbc.sql(
            "SELECT reconciliation_id FROM ledger.reconciliations"
                + " WHERE status IN ('started', 'in_progress') ORDER BY id LIMIT ?")
        .param(limit)
        .query((rs, n) -> Objects.requireNonNull(rs.getString(1)))
        .list();
  }
}
