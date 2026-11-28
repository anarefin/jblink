package com.jblink.ledger.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import com.jblink.ledger.testsupport.LedgerContainers;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class BaselineMigrationIT {

  @BeforeAll
  static void migrate() {
    LedgerContainers.startAndMigrate();
  }

  @Test
  void baselineCreatesLedgerSchemaOwnedByLedgerOwner() throws SQLException {
    assertThat(
            querySingle(
                "SELECT nspowner::regrole::text FROM pg_namespace WHERE nspname = 'ledger'"))
        .isEqualTo("ledger_owner");
  }

  @Test
  void flywayRunsAsLedgerOwner() throws SQLException {
    assertThat(
            querySingle(
                "SELECT DISTINCT installed_by FROM ledger.flyway_schema_history WHERE success"))
        .isEqualTo("ledger_owner");
  }

  @Test
  void runtimeRoleCannotBypassRowLevelSecurity() throws SQLException {
    assertThat(
            querySingle(
                "SELECT rolbypassrls || ',' || rolcanlogin FROM pg_roles WHERE rolname = 'ledger_app'"))
        .isEqualTo("false,true");
    assertThat(querySingle("SELECT rolsuper::text FROM pg_roles WHERE rolname = 'ledger_app'"))
        .isEqualTo("false");
  }

  @Test
  void adminRoleBypassesRowLevelSecurity() throws SQLException {
    assertThat(
            querySingle("SELECT rolbypassrls::text FROM pg_roles WHERE rolname = 'ledger_admin'"))
        .isEqualTo("true");
  }

  @Test
  void runtimeRoleConnectsAndResolvesTheLedgerSchema() throws SQLException {
    try (Connection c =
            DriverManager.getConnection(
                LedgerContainers.jdbcUrl(),
                LedgerContainers.APP_USER,
                LedgerContainers.APP_PASSWORD);
        ResultSet rs =
            c.createStatement()
                .executeQuery(
                    "SELECT current_user, current_schema(),"
                        + " has_schema_privilege('ledger', 'USAGE'),"
                        + " has_schema_privilege('ledger', 'CREATE')")) {
      rs.next();
      assertThat(rs.getString(1)).isEqualTo("ledger_app");
      assertThat(rs.getString(2)).isEqualTo("ledger");
      assertThat(rs.getBoolean(3)).isTrue();
      assertThat(rs.getBoolean(4)).isFalse();
    }
  }

  @Test
  void baselineCreatesNoBusinessTables() throws SQLException {
    assertThat(queryAll("SELECT tablename FROM pg_tables WHERE schemaname = 'ledger'"))
        .containsExactly("flyway_schema_history");
  }

  private static String querySingle(String sql) throws SQLException {
    List<String> rows = queryAll(sql);
    assertThat(rows).hasSize(1);
    return rows.getFirst();
  }

  private static List<String> queryAll(String sql) throws SQLException {
    try (Connection c = LedgerContainers.superuserConnection();
        ResultSet rs = c.createStatement().executeQuery(sql)) {
      List<String> rows = new ArrayList<>();
      while (rs.next()) {
        rows.add(rs.getString(1));
      }
      return rows;
    }
  }
}
