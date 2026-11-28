package com.jblink.ledger.persistence.repository;

import java.sql.Connection;
import java.sql.SQLException;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Repository;

/**
 * Database reachability probe behind {@code GET /health} (Jblink {@code cmd/server.go:180-202}).
 */
@Repository
@TouchesNoTenantTable
public class DatabaseHealthRepository {

  private static final Logger log = LoggerFactory.getLogger(DatabaseHealthRepository.class);
  private static final int VALIDATION_TIMEOUT_SECONDS = 2;

  private final DataSource dataSource;

  public DatabaseHealthRepository(DataSource dataSource) {
    this.dataSource = dataSource;
  }

  /** True when a pooled connection can be obtained and validated. */
  public boolean isReachable() {
    try (Connection connection = dataSource.getConnection()) {
      return connection.isValid(VALIDATION_TIMEOUT_SECONDS);
    } catch (SQLException e) {
      // Only the SQL state and class: driver messages can echo connection details.
      log.warn(
          "database health check failed: {} (SQLState {})",
          e.getClass().getSimpleName(),
          e.getSQLState());
      return false;
    }
  }
}
