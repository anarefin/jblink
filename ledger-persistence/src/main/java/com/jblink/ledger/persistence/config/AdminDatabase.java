package com.jblink.ledger.persistence.config;

import com.zaxxer.hikari.HikariDataSource;
import javax.sql.DataSource;

/**
 * The {@code ledger_admin} (BYPASSRLS) pool. Deliberately not a {@link DataSource} bean, so the
 * Boot-managed {@code ledger_app} datasource stays the only one JPA and the health check see. The
 * pool connects on first use, so CLI commands that never touch it need no admin credentials.
 */
public final class AdminDatabase implements AutoCloseable {

  /** Qualifier of the transaction manager for {@code ledger_admin} work. */
  public static final String TRANSACTION_MANAGER = "adminTransactionManager";

  private final HikariDataSource dataSource;

  AdminDatabase(String url, AdminDataSourceProperties properties) {
    HikariDataSource ds = new HikariDataSource();
    ds.setPoolName("ledger-admin");
    ds.setJdbcUrl(url);
    ds.setUsername(properties.username());
    ds.setPassword(properties.password());
    ds.setMaximumPoolSize(properties.maximumPoolSize());
    ds.setMinimumIdle(0);
    this.dataSource = ds;
  }

  public DataSource dataSource() {
    return dataSource;
  }

  @Override
  public void close() {
    dataSource.close();
  }
}
