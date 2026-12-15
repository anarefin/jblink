package com.jblink.ledger.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jblink.ledger.testsupport.LedgerContainers;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Jledger ticket 10 (Q13, D-110.1): {@code ledger_events} is an append-only log, partitioned by
 * month, with a single-row counter. Plain JDBC: the guards hold whatever the application does.
 *
 * <p>It runs in a migrated database of its own: it writes events with seqs far above the counter,
 * which would hide later events from the feed readers of the service tests.
 */
class LedgerEventsSchemaIT {

  private static String url = "";

  @BeforeAll
  static void migrate() {
    url = LedgerContainers.createMigratedDatabase("events_schema_" + ProcessHandle.current().pid());
  }

  @Test
  void theCounterIsASingleSeededRow() throws SQLException {
    assertThat(query("SELECT count(*)::text FROM ledger.ledger_event_counters"))
        .containsExactly("1");
    assertThatThrownBy(
            () -> app("INSERT INTO ledger.ledger_event_counters (id, last_seq) VALUES (FALSE, 1)"))
        .hasMessageContaining("ledger_event_counters_single_row");
    assertThatThrownBy(
            () -> app("INSERT INTO ledger.ledger_event_counters (id, last_seq) VALUES (TRUE, 1)"))
        .hasMessageContaining("ledger_event_counters_pkey");
  }

  @Test
  void eventsAreAppendOnlyForEveryRole() throws SQLException {
    String aggregate = "txn_" + UUID.randomUUID();
    app(insert(seq(), "transaction.applied", aggregate));
    assertThat(
            appQuery(
                "SELECT type FROM ledger.ledger_events WHERE aggregate_id = '" + aggregate + "'"))
        .containsExactly("transaction.applied");

    assertThatThrownBy(() -> app("UPDATE ledger.ledger_events SET type = 'x'"))
        .hasMessageContaining("permission denied");
    assertThatThrownBy(() -> app("DELETE FROM ledger.ledger_events"))
        .hasMessageContaining("permission denied");
    assertThatThrownBy(() -> app("TRUNCATE ledger.ledger_events"))
        .hasMessageContaining("permission denied");
    // Not even the owner may change or delete an event.
    assertThatThrownBy(() ->
            su("UPDATE ledger.ledger_events SET type = 'x' WHERE aggregate_id = ?", aggregate))
        .hasMessageContaining("append-only");
    assertThatThrownBy(
            () -> su("DELETE FROM ledger.ledger_events WHERE aggregate_id = ?", aggregate))
        .hasMessageContaining("append-only");
    assertThatThrownBy(() -> su("TRUNCATE ledger.ledger_events"))
        .hasMessageContaining("append-only");
  }

  @Test
  void aSeqAndADedupKeyAreEachRecordedOnce() throws SQLException {
    // A partitioned table cannot hold a unique index without the partition key, so the
    // non-partitioned key index carries the uniqueness of seq and of dedup_key.
    String k1 = "k1_" + UUID.randomUUID();
    String k2 = "k2_" + UUID.randomUUID();
    long seq = seq();
    app(key(k1, seq));

    assertThatThrownBy(() -> app(key(k2, seq))).hasMessageContaining("ledger_event_keys_seq");
    assertThatThrownBy(() -> app(key(k1, seq + 1))).hasMessageContaining("ledger_event_keys_pkey");
    assertThatThrownBy(() -> app("DELETE FROM ledger.ledger_event_keys"))
        .hasMessageContaining("permission denied");
  }

  @Test
  void theInboxHoldsEachKeyOnceWithItsWriterXid() throws SQLException {
    // ADR 0006: a posting writes its events here without a seq; the sequencer reads and deletes.
    String key = "inbox_" + UUID.randomUUID();
    String insert =
        "INSERT INTO ledger.ledger_event_inbox (event_id, dedup_key, type, aggregate_type,"
            + " aggregate_id, payload) VALUES (gen_random_uuid(), '"
            + key
            + "', 'transaction.applied', 'transaction', 'txn_1', '{}')";
    app(insert);
    assertThatThrownBy(() -> app(insert)).hasMessageContaining("ledger_event_inbox_dedup_key");
    assertThat(
            appQuery(
                "SELECT (xid IS NOT NULL AND xid <= pg_current_xact_id())::text"
                    + " FROM ledger.ledger_event_inbox WHERE dedup_key = '"
                    + key
                    + "'"))
        .containsExactly("true");
    assertThat(query("SELECT current_setting('track_commit_timestamp')")).containsExactly("on");
    app("DELETE FROM ledger.ledger_event_inbox WHERE dedup_key = '" + key + "'");
    assertThatThrownBy(() -> app("UPDATE ledger.ledger_event_inbox SET type = 'x'"))
        .hasMessageContaining("permission denied");
  }

  @Test
  void theLogIsPartitionedByMonthAheadOfTime() throws SQLException {
    assertThat(
            query(
                "SELECT relkind::text FROM pg_class WHERE oid = 'ledger.ledger_events'::regclass"))
        .containsExactly("p");
    su("SELECT ledger.ensure_ledger_events_partitions(?)", "3");
    // The app role may run the maintenance function too (it is SECURITY DEFINER).
    app("SELECT ledger.ensure_ledger_events_partitions(3)");

    List<String> partitions =
        query(
            "SELECT c.relname FROM pg_inherits i JOIN pg_class c ON c.oid = i.inhrelid"
                + " WHERE i.inhparent = 'ledger.ledger_events'::regclass");
    LocalDate month = LocalDate.now(ZoneOffset.UTC).withDayOfMonth(1);
    DateTimeFormatter name = DateTimeFormatter.ofPattern("'ledger_events_'yyyy_MM");
    for (int i = 0; i <= 3; i++) {
      assertThat(partitions).contains(name.format(month.plusMonths(i)));
    }
    assertThat(partitions).contains("ledger_events_default");
  }

  /** A seq far above any the application's counter hands out in a test run. */
  private static long seq() {
    return ThreadLocalRandom.current().nextLong(1_000_000_000L, Long.MAX_VALUE / 2);
  }

  private static String key(String dedupKey, long seq) {
    return "INSERT INTO ledger.ledger_event_keys (dedup_key, seq) VALUES ('"
        + dedupKey
        + "', "
        + seq
        + ")";
  }

  private static String insert(long seq, String type, String aggregateId) {
    return "INSERT INTO ledger.ledger_events (event_id, seq, type, aggregate_type, aggregate_id,"
        + " payload) VALUES (gen_random_uuid(), "
        + seq
        + ", '"
        + type
        + "', 'transaction', '"
        + aggregateId
        + "', '{\"a\":1}')";
  }

  private static void app(String sql) throws SQLException {
    try (Connection c = appConnection();
        PreparedStatement ps = c.prepareStatement(sql)) {
      ps.execute();
    }
  }

  private static List<String> appQuery(String sql) throws SQLException {
    try (Connection c = appConnection();
        PreparedStatement ps = c.prepareStatement(sql);
        ResultSet rs = ps.executeQuery()) {
      List<String> rows = new ArrayList<>();
      while (rs.next()) {
        rows.add(rs.getString(1));
      }
      return rows;
    }
  }

  private static Connection appConnection() throws SQLException {
    return DriverManager.getConnection(
        url, LedgerContainers.APP_USER, LedgerContainers.APP_PASSWORD);
  }

  private static void su(String sql, String... args) throws SQLException {
    try (Connection c = superuserConnection();
        PreparedStatement ps = c.prepareStatement(sql)) {
      for (int i = 0; i < args.length; i++) {
        if (args[i].matches("\\d+")) {
          ps.setInt(i + 1, Integer.parseInt(args[i]));
        } else {
          ps.setString(i + 1, args[i]);
        }
      }
      ps.execute();
    }
  }

  private static Connection superuserConnection() throws SQLException {
    return DriverManager.getConnection(
        url, LedgerContainers.postgres().getUsername(), LedgerContainers.postgres().getPassword());
  }

  private static List<String> query(String sql) {
    try (Connection c = superuserConnection();
        PreparedStatement ps = c.prepareStatement(sql);
        ResultSet rs = ps.executeQuery()) {
      List<String> rows = new ArrayList<>();
      while (rs.next()) {
        rows.add(rs.getString(1));
      }
      return rows;
    } catch (SQLException e) {
      throw new IllegalStateException(e);
    }
  }
}
