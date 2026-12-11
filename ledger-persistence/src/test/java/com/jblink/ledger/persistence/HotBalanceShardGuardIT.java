package com.jblink.ledger.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jblink.ledger.testsupport.LedgerContainers;
import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

/**
 * V120.1 at the database, over JDBC: shard rows of a hot balance are append-only like the balance
 * row (V106.1). A shard's committed totals only grow, its identity never changes, and no role can
 * DELETE or TRUNCATE shards. Postings, rebalance transfers (debit one shard, credit another) and
 * inflight commits still pass, and the named shard-sum functions read the aggregate.
 */
@SpringBootTest(
    classes = PersistenceTestApplication.class,
    properties = "spring.flyway.enabled=false")
@Import(LedgerContainersConfiguration.class)
class HotBalanceShardGuardIT {

  String tenant;
  String ledger;
  String id;

  @BeforeEach
  void seed() throws SQLException {
    tenant = "tnt_" + UUID.randomUUID();
    ledger = "ldg_" + UUID.randomUUID();
    id = "bln_" + UUID.randomUUID();
    try (Connection c = LedgerContainers.superuserConnection()) {
      exec(c, "INSERT INTO ledger.tenants (tenant_id, name) VALUES (?, 'h')", tenant);
      exec(
          c,
          "INSERT INTO ledger.ledgers (tenant_id, ledger_id, name) VALUES (?, ?, 'h')",
          tenant,
          ledger);
      exec(
          c,
          "INSERT INTO ledger.balances (tenant_id, balance_id, ledger_id, currency, shard_count)"
              + " VALUES (?, ?, ?, 'USD', 8)",
          tenant,
          id,
          ledger);
    }
    try (Connection c = app()) {
      shard(c, 0, "credit_balance = credit_balance + 100, balance = balance + 100");
      shard(c, 1, "credit_balance = credit_balance + 50, balance = balance + 50");
    }
  }

  @Test
  void aShardCreditTotalCannotDecrease() throws SQLException {
    try (Connection c = app()) {
      assertThatThrownBy(() -> shard(c, 0, "credit_balance = 40, balance = 40"))
          .hasMessageContaining("credit_balance cannot decrease");
    }
  }

  @Test
  void aShardDebitTotalCannotDecrease() throws SQLException {
    try (Connection c = app()) {
      shard(c, 0, "debit_balance = 30, balance = 70");
      assertThatThrownBy(() -> shard(c, 0, "debit_balance = 10, balance = 90"))
          .hasMessageContaining("debit_balance cannot decrease");
    }
  }

  @Test
  void aShardsIdentityCannotChange() throws SQLException {
    try (Connection c = app()) {
      assertThatThrownBy(() -> shard(c, 0, "shard_no = 9")).hasMessageContaining("identity");
    }
  }

  @Test
  void theApplicationRoleCannotDeleteOrTruncateShards() throws SQLException {
    try (Connection c = app()) {
      assertThatThrownBy(
              () -> exec(c, "DELETE FROM ledger.balance_shards WHERE balance_id = ?", id))
          .hasMessageContaining("permission denied");
      assertThatThrownBy(() -> exec(c, "TRUNCATE ledger.balance_shards"))
          .hasMessageContaining("permission denied");
    }
  }

  @Test
  void evenTheOwnerCannotDeleteOrTruncateShards() throws SQLException {
    try (Connection c = LedgerContainers.superuserConnection()) {
      c.setAutoCommit(false);
      try {
        assertThatThrownBy(
                () -> exec(c, "DELETE FROM ledger.balance_shards WHERE balance_id = ?", id))
            .hasMessageContaining("cannot be deleted");
        c.rollback();
        assertThatThrownBy(() -> exec(c, "TRUNCATE ledger.balance_shards"))
            .hasMessageContaining("append-only");
      } finally {
        c.rollback();
      }
    }
  }

  // The rebalancer's zero-sum transfer: shard 0 is debited, shard 2 credited; both totals grow.
  @Test
  void aRebalanceTransferAndAnInflightCommitStillPass() throws SQLException {
    try (Connection c = app()) {
      shard(c, 0, "debit_balance = debit_balance + 40, balance = balance - 40");
      shard(c, 2, "credit_balance = credit_balance + 40, balance = balance + 40");
      shard(
          c,
          1,
          "inflight_debit_balance = inflight_debit_balance + 20,"
              + " inflight_balance = inflight_balance - 20");
      shard(
          c,
          1,
          "inflight_debit_balance = inflight_debit_balance - 20,"
              + " inflight_balance = inflight_balance + 20,"
              + " debit_balance = debit_balance + 20, balance = balance - 20");
    }
    assertThat(text("SELECT balance::text FROM ledger.balances_aggregate WHERE balance_id = ?"))
        .isEqualTo("130");
  }

  @Test
  void theNamedShardSumsReadEachComponent() throws SQLException {
    try (Connection c = app()) {
      shard(c, 0, "debit_balance = debit_balance + 30, balance = balance - 30");
    }
    assertThat(text("SELECT ledger.shards_net(?)::text")).isEqualTo("120");
    assertThat(text("SELECT ledger.shards_credit(?)::text")).isEqualTo("150");
    assertThat(text("SELECT ledger.shards_debit(?)::text")).isEqualTo("30");
    assertThat(text("SELECT ledger.shards_writes(?)::text")).isEqualTo("3");
  }

  private void shard(Connection c, int shard, String set) throws SQLException {
    try (PreparedStatement ps =
        c.prepareStatement(
            "UPDATE ledger.balance_shards SET "
                + set
                + ", version = version + 1"
                + " WHERE balance_id = ? AND shard_no = ?")) {
      ps.setString(1, id);
      ps.setInt(2, shard);
      assertThat(ps.executeUpdate()).isOne();
    }
  }

  private String text(String sql) throws SQLException {
    try (Connection c = app();
        PreparedStatement ps = c.prepareStatement(sql)) {
      ps.setString(1, id);
      try (ResultSet rs = ps.executeQuery()) {
        rs.next();
        return rs.getString(1);
      }
    }
  }

  private Connection app() throws SQLException {
    Connection c =
        DriverManager.getConnection(
            LedgerContainers.jdbcUrl(), LedgerContainers.APP_USER, LedgerContainers.APP_PASSWORD);
    exec(c, "SELECT set_config('app.tenant_id', ?, false)", tenant);
    return c;
  }

  private static void exec(Connection c, String sql, String... args) throws SQLException {
    try (PreparedStatement ps = c.prepareStatement(sql)) {
      for (int i = 0; i < args.length; i++) {
        ps.setString(i + 1, args[i]);
      }
      ps.execute();
    }
  }
}
