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
 * Jledger 15 (D-115.1, D-115.2) at the database, as the application role over JDBC: the append-only
 * guard lets a balance's amounts move into its shards only in the converting UPDATE, only without
 * inflight funds, and the shards then hold exactly the old amounts; {@code src_ne_dst} admits a
 * same-balance row only for an {@code internal.rebalance.} reference.
 */
@SpringBootTest(
    classes = PersistenceTestApplication.class,
    properties = "spring.flyway.enabled=false")
@Import(LedgerContainersConfiguration.class)
class HotBalanceConversionSchemaIT {

  static final String CONVERT =
      "UPDATE ledger.balances SET shard_count = ?, balance = 0, credit_balance = 0,"
          + " debit_balance = 0, inflight_balance = 0, inflight_credit_balance = 0,"
          + " inflight_debit_balance = 0 WHERE balance_id = ?";

  String tenant;
  String ledger;

  @BeforeEach
  void seed() throws SQLException {
    tenant = "tnt_" + UUID.randomUUID();
    ledger = "ldg_" + UUID.randomUUID();
    try (Connection c = LedgerContainers.superuserConnection()) {
      exec(c, "INSERT INTO ledger.tenants (tenant_id, name) VALUES (?, 'h')", tenant);
      exec(
          c,
          "INSERT INTO ledger.ledgers (tenant_id, ledger_id, name) VALUES (?, ?, 'h')",
          tenant,
          ledger);
    }
  }

  @Test
  void convertingMovesTheExactAmountsIntoTheShards() throws SQLException {
    String id = balance(1003, 200, 0);
    try (Connection c = app()) {
      convert(c, id, 8);
    }
    // balance 803 over 8 shards: 100 each, the 3 extra minor units on shards 0-2.
    assertThat(
            text(
                "SELECT string_agg(balance::text, ',' ORDER BY shard_no)"
                    + " FROM ledger.balance_shards WHERE balance_id = ?",
                id))
        .isEqualTo("101,101,101,100,100,100,100,100");
    assertThat(
            text(
                "SELECT sum(credit_balance)::text FROM ledger.balance_shards"
                    + " WHERE balance_id = ?",
                id))
        .isEqualTo("1003");
    assertThat(
            text(
                "SELECT sum(debit_balance)::text FROM ledger.balance_shards"
                    + " WHERE balance_id = ?",
                id))
        .isEqualTo("200");
    assertThat(text("SELECT balance::text FROM ledger.balances_aggregate WHERE balance_id = ?", id))
        .isEqualTo("803");
  }

  @Test
  void anInflightBalanceCannotBeConverted() throws SQLException {
    String id = balance(1000, 0, 50);
    try (Connection c = app()) {
      assertThatThrownBy(() -> convert(c, id, 8)).hasMessageContaining("inflight");
    }
  }

  @Test
  void amountsStillNeverDecreaseOutsideAConversion() throws SQLException {
    String id = balance(1000, 0, 0);
    try (Connection c = app()) {
      assertThatThrownBy(() ->
              exec(
                  c,
                  "UPDATE ledger.balances SET credit_balance = 0, balance = 0"
                      + " WHERE balance_id = ?",
                  id))
          .hasMessageContaining("credit_balance cannot decrease");
      // A conversion that keeps any amount on the row is refused too.
      assertThatThrownBy(
              () -> exec(c, "UPDATE ledger.balances SET shard_count = 8 WHERE balance_id = ?", id))
          .hasMessageContaining("must move every amount");
    }
  }

  @Test
  void onlyARebalanceRowMayHaveTheSameSourceAndDestination() throws SQLException {
    String id = balance(0, 0, 0);
    try (Connection c = app()) {
      assertThatThrownBy(() -> transaction(c, id, "ref_" + UUID.randomUUID()))
          .hasMessageContaining("src_ne_dst");
      transaction(c, id, "internal.rebalance.txn_" + UUID.randomUUID());
    }
  }

  private void transaction(Connection c, String balance, String reference) throws SQLException {
    exec(
        c,
        "INSERT INTO ledger.transactions (tenant_id, transaction_id, source, destination,"
            + " reference, amount, precise_amount, precision, currency, status, effective_date)"
            + " VALUES (?, ?, ?, ?, ?, 1, 100, 100, 'USD', 'APPLIED', now())",
        tenant,
        "txn_" + UUID.randomUUID(),
        balance,
        balance,
        reference);
  }

  private static void convert(Connection c, String id, int shardCount) throws SQLException {
    try (PreparedStatement ps = c.prepareStatement(CONVERT)) {
      ps.setInt(1, shardCount);
      ps.setString(2, id);
      assertThat(ps.executeUpdate()).isOne();
    }
  }

  /** An ordinary balance with these totals (inflight = an inflight debit held). */
  private String balance(long credit, long debit, long inflightDebit) throws SQLException {
    String id = "bln_" + UUID.randomUUID();
    try (Connection c = LedgerContainers.superuserConnection();
        PreparedStatement ps =
            c.prepareStatement(
                "INSERT INTO ledger.balances (tenant_id, balance_id, ledger_id, currency,"
                    + " precision, credit_balance, debit_balance, balance,"
                    + " inflight_debit_balance, inflight_balance)"
                    + " VALUES (?, ?, ?, 'USD', 100, ?, ?, ?, ?, ?)")) {
      ps.setString(1, tenant);
      ps.setString(2, id);
      ps.setString(3, ledger);
      ps.setLong(4, credit);
      ps.setLong(5, debit);
      ps.setLong(6, credit - debit);
      ps.setLong(7, inflightDebit);
      ps.setLong(8, -inflightDebit);
      ps.executeUpdate();
    }
    return id;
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

  private static String text(String sql, String arg) throws SQLException {
    try (Connection c = LedgerContainers.superuserConnection();
        PreparedStatement ps = c.prepareStatement(sql)) {
      ps.setString(1, arg);
      try (ResultSet rs = ps.executeQuery()) {
        rs.next();
        return rs.getString(1);
      }
    }
  }
}
