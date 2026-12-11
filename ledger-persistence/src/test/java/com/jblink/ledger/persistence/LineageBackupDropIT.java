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
 * Jledger ticket 02 (Q14/15; D-102.1, D-102.2): the forward-only migration that removes lineage's
 * database footprint.
 */
class LineageBackupDropIT {

  @BeforeAll
  static void migrate() {
    LedgerContainers.startAndMigrate();
  }

  @Test
  void theLineageMappingsTableIsGone() throws SQLException {
    assertThat(queryAll("SELECT tablename FROM pg_tables WHERE schemaname = 'ledger'"))
        .doesNotContain("lineage_mappings");
  }

  @Test
  void balancesHaveNoLineageColumns() throws SQLException {
    assertThat(
            queryAll(
                "SELECT column_name FROM information_schema.columns"
                    + " WHERE table_schema = 'ledger' AND table_name = 'balances'"))
        .isNotEmpty()
        .doesNotContain("track_fund_lineage", "allocation_strategy");
  }

  @Test
  void theLineageOutboxIndexIsGone() throws SQLException {
    assertThat(queryAll("SELECT indexname FROM pg_indexes WHERE schemaname = 'ledger'"))
        .isNotEmpty()
        .doesNotContain("outbox_events_lineage_pending_idx");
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
