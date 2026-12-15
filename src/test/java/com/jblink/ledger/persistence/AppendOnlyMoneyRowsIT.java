package com.jblink.ledger.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jblink.ledger.testsupport.LedgerContainers;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Jledger ticket 06 (Q4): committed money rows are append-only even for the app's own role, and
 * every {@code meta_data} change of a ledger, balance or transaction is versioned in {@code
 * metadata_history}. Plain JDBC: these guards must hold whatever the application does.
 */
class AppendOnlyMoneyRowsIT {

  String ledgerA;
  String srcA;
  String dstA;
  String txnA;

  @BeforeAll
  static void migrate() {
    LedgerContainers.startAndMigrate();
  }

  @BeforeEach
  void seed() throws SQLException {
    ledgerA = "ldg_" + UUID.randomUUID();
    su("INSERT INTO ledger.ledgers (ledger_id, name) VALUES (?, 'a')", ledgerA);
    srcA = balance(ledgerA);
    dstA = balance(ledgerA);
    txnA = "txn_" + UUID.randomUUID();
    su(
        "INSERT INTO ledger.transactions (transaction_id, source, destination,"
            + " reference, amount, precise_amount, precision, currency, status, effective_date)"
            + " VALUES (?, ?, ?, ?, 1, 100, 100, 'USD', 'APPLIED', now())",
        txnA,
        srcA,
        dstA,
        "ref_" + UUID.randomUUID());
  }

  @Test
  void eachCommittedMoneyColumnOfATransactionIsImmutable() {
    for (String[] change :
        List.of(
            new String[] {"amount", "amount = 2"},
            new String[] {"precise_amount", "precise_amount = 200"},
            new String[] {"currency", "currency = 'EUR'"},
            new String[] {"source", "source = NULL"},
            new String[] {"destination", "destination = NULL"},
            new String[] {"status", "status = 'VOID'"})) {
      assertThatThrownBy(() ->
              su("UPDATE ledger.transactions SET " + change[1] + " WHERE transaction_id = ?", txnA))
          .as(change[0])
          .hasMessageContaining("transaction " + txnA + " is immutable: " + change[0]);
    }
  }

  @Test
  void theAppRoleCannotDeleteOrTruncateMoneyRows() {
    for (String table :
        List.of("transactions", "balances", "transaction_journal", "balance_snapshots")) {
      assertThatThrownBy(() -> app(null, "DELETE FROM ledger." + table))
          .as(table)
          .hasMessageContaining("permission denied");
      assertThatThrownBy(() -> app(null, "TRUNCATE ledger." + table))
          .as(table)
          .hasMessageContaining("permission denied");
    }
    // Not even the owner can delete a balance or a journal row.
    assertThatThrownBy(() -> su("DELETE FROM ledger.balances WHERE balance_id = ?", srcA))
        .hasMessageContaining("cannot be deleted");
    assertThatThrownBy(
            () -> su("DELETE FROM ledger.transaction_journal WHERE transaction_id = ?", txnA))
        .hasMessageContaining("append-only");
    assertThatThrownBy(() ->
            su(
                "UPDATE ledger.transaction_journal SET succeeded = false"
                    + " WHERE transaction_id = ?",
                txnA))
        .hasMessageContaining("append-only");
  }

  @Test
  void aBalanceKeepsItsIdentityAndItsCommittedTotalsNeverShrink() throws SQLException {
    su(
        "UPDATE ledger.balances SET credit_balance = 10, balance = 10, version = version + 1"
            + " WHERE balance_id = ?",
        srcA);
    assertThatThrownBy(() ->
            su(
                "UPDATE ledger.balances SET credit_balance = 5, balance = 5"
                    + " WHERE balance_id = ?",
                srcA))
        .hasMessageContaining("credit_balance cannot decrease");
    su("UPDATE ledger.balances SET debit_balance = 4, balance = 6 WHERE balance_id = ?", srcA);
    assertThatThrownBy(() ->
            su(
                "UPDATE ledger.balances SET debit_balance = 3, balance = 7"
                    + " WHERE balance_id = ?",
                srcA))
        .hasMessageContaining("debit_balance cannot decrease");
    for (String set :
        List.of(
            "ledger_id = '" + ledgerA + "x'",
            "balance_id = 'other'",
            "created_at = now() - interval '1 day'")) {
      assertThatThrownBy(
              () -> su("UPDATE ledger.balances SET " + set + " WHERE balance_id = ?", srcA))
          .as(set)
          .hasMessageContaining("cannot change");
    }
  }

  @Test
  void everyMetadataChangeIsVersionedWithWhoWhenOldAndNew() throws SQLException {
    app("key_abc", "UPDATE ledger.ledgers SET meta_data = '{\"a\": 1}'" + whereLedger());
    app("key_abc", "UPDATE ledger.ledgers SET meta_data = '{\"a\": 2}'" + whereLedger());
    app("key_abc", "UPDATE ledger.ledgers SET name = 'renamed'" + whereLedger());
    app(
        null,
        "UPDATE ledger.balances SET meta_data = meta_data || '{\"b\": true}' WHERE balance_id = '"
            + srcA
            + "'");
    app(
        "master_key",
        "UPDATE ledger.transactions SET meta_data = '{\"t\": \"x\"}' WHERE transaction_id = '"
            + txnA
            + "'");

    assertThat(
            history(
                "SELECT concat_ws('|', entity_type, changed_by, old_value::text, new_value::text)"
                    + " FROM ledger.metadata_history WHERE entity_id = '"
                    + ledgerA
                    + "' ORDER BY id"))
        .containsExactly("ledger|key_abc|{}|{\"a\": 1}", "ledger|key_abc|{\"a\": 1}|{\"a\": 2}");
    assertThat(
            history(
                "SELECT concat_ws('|', entity_type, changed_by, new_value::text)"
                    + " FROM ledger.metadata_history WHERE entity_id = '"
                    + srcA
                    + "'"))
        .containsExactly("balance|ledger_app|{\"b\": true}");
    assertThat(
            history(
                "SELECT concat_ws('|', entity_type, changed_by, new_value::text,"
                    + " (changed_at IS NOT NULL)::text)"
                    + " FROM ledger.metadata_history WHERE entity_id = '"
                    + txnA
                    + "'"))
        .containsExactly("transaction|master_key|{\"t\": \"x\"}|true");
  }

  @Test
  void metadataHistoryIsAppendOnly() throws SQLException {
    app("key_abc", "UPDATE ledger.ledgers SET meta_data = '{\"a\": 1}'" + whereLedger());

    assertThat(
            history(
                "SELECT entity_type FROM ledger.metadata_history WHERE entity_id = '"
                    + ledgerA
                    + "'"))
        .containsExactly("ledger");
    assertThatThrownBy(() -> app(null, "UPDATE ledger.metadata_history SET changed_by = 'x'"))
        .hasMessageContaining("permission denied");
    assertThatThrownBy(() -> app(null, "DELETE FROM ledger.metadata_history"))
        .hasMessageContaining("permission denied");
    assertThatThrownBy(() -> su("DELETE FROM ledger.metadata_history WHERE entity_id = ?", ledgerA))
        .hasMessageContaining("append-only");
  }

  private String whereLedger() {
    return " WHERE ledger_id = '" + ledgerA + "'";
  }

  private static String balance(String ledger) throws SQLException {
    String id = "bln_" + UUID.randomUUID();
    su(
        "INSERT INTO ledger.balances (balance_id, ledger_id, currency, precision)"
            + " VALUES (?, ?, 'USD', 100)",
        id,
        ledger);
    return id;
  }

  /** One statement as {@code ledger_app}, with (optionally) the actor bound. */
  private static void app(@Nullable String actor, String sql) throws SQLException {
    try (Connection c = appConnection(actor);
        PreparedStatement ps = c.prepareStatement(sql)) {
      ps.execute();
    }
  }

  private static List<String> history(String sql) throws SQLException {
    try (Connection c = appConnection(null);
        PreparedStatement ps = c.prepareStatement(sql);
        ResultSet rs = ps.executeQuery()) {
      List<String> rows = new ArrayList<>();
      while (rs.next()) {
        rows.add(rs.getString(1));
      }
      return rows;
    }
  }

  private static Connection appConnection(@Nullable String actor) throws SQLException {
    Connection c =
        DriverManager.getConnection(
            LedgerContainers.jdbcUrl(), LedgerContainers.APP_USER, LedgerContainers.APP_PASSWORD);
    try (PreparedStatement bind = c.prepareStatement("SELECT set_config('app.actor', ?, false)")) {
      bind.setString(1, actor == null ? "" : actor);
      bind.execute();
    }
    return c;
  }

  private static void su(String sql, String... args) throws SQLException {
    try (Connection c = LedgerContainers.superuserConnection();
        PreparedStatement ps = c.prepareStatement(sql)) {
      for (int i = 0; i < args.length; i++) {
        ps.setString(i + 1, args[i]);
      }
      ps.executeUpdate();
    }
  }
}
