package com.jblink.ledger.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import com.jblink.ledger.testsupport.LedgerContainers;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Jledger ticket 05 (Q8, Q14/15; D-105.1): the forward-only migration that removes identities and
 * the tenant tokenization key from the database.
 */
class IdentityDropIT {

  @BeforeAll
  static void migrate() {
    LedgerContainers.startAndMigrate();
  }

  @Test
  void theIdentityTableIsGone() throws SQLException {
    assertThat(queryAll("SELECT tablename FROM pg_tables WHERE schemaname = 'ledger'"))
        .isNotEmpty()
        .doesNotContain("identity");
  }

  @Test
  void balancesHaveNoIdentityColumn() throws SQLException {
    assertThat(columns("balances")).isNotEmpty().doesNotContain("identity_id");
  }

  @Test
  void tenantsHaveNoTokenizationKey() throws SQLException {
    assertThat(columns("tenants")).isNotEmpty().doesNotContain("tokenization_key_ref");
  }

  private static List<String> columns(String table) throws SQLException {
    return queryAll(
        "SELECT column_name FROM information_schema.columns"
            + " WHERE table_schema = 'ledger' AND table_name = '"
            + table
            + "'");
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
