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
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Jledger ticket 10 (Q13, D-110.1): {@code ledger_events} is an append-only, tenant-isolated log,
 * partitioned by month, with a per-tenant counter. Plain JDBC: the guards hold whatever the
 * application does.
 */
class LedgerEventsSchemaIT {

  String tenantA;
  String tenantB;

  @BeforeAll
  static void migrate() {
    LedgerContainers.startAndMigrate();
  }

  @BeforeEach
  void seed() throws SQLException {
    tenantA = "tnt_" + UUID.randomUUID();
    tenantB = "tnt_" + UUID.randomUUID();
    su("INSERT INTO ledger.tenants (tenant_id, name) VALUES (?, 'A'), (?, 'B')", tenantA, tenantB);
  }

  @Test
  void eachTenantSeesOnlyItsOwnEvents() throws SQLException {
    app(tenantA, insert(1, "transaction.applied"));
    app(tenantB, insert(1, "transaction.applied"));

    assertThat(appQuery(tenantA, "SELECT tenant_id FROM ledger.ledger_events"))
        .containsExactly(tenantA);
    assertThat(appQuery(tenantB, "SELECT tenant_id FROM ledger.ledger_events"))
        .containsExactly(tenantB);
    // Writing another tenant's event is refused by the policy's WITH CHECK.
    assertThatThrownBy(() ->
            app(
                tenantA,
                "INSERT INTO ledger.ledger_events (event_id, tenant_id, seq, type, aggregate_type,"
                    + " aggregate_id, payload) VALUES (gen_random_uuid(), '"
                    + tenantB
                    + "', 2, 'x', 'x', 'x', '{}')"))
        .hasMessageContaining("row-level security");
    app(
        tenantA,
        "INSERT INTO ledger.ledger_event_counters (tenant_id, last_seq) VALUES (DEFAULT, 1)");
    assertThat(appQuery(tenantB, "SELECT tenant_id FROM ledger.ledger_event_counters")).isEmpty();
  }

  @Test
  void eventsAreAppendOnlyForEveryRole() throws SQLException {
    app(tenantA, insert(1, "transaction.applied"));

    assertThatThrownBy(() -> app(tenantA, "UPDATE ledger.ledger_events SET type = 'x'"))
        .hasMessageContaining("permission denied");
    assertThatThrownBy(() -> app(tenantA, "DELETE FROM ledger.ledger_events"))
        .hasMessageContaining("permission denied");
    assertThatThrownBy(() -> app(tenantA, "TRUNCATE ledger.ledger_events"))
        .hasMessageContaining("permission denied");
    // Not even the owner may change or delete an event.
    assertThatThrownBy(
            () -> su("UPDATE ledger.ledger_events SET type = 'x' WHERE tenant_id = ?", tenantA))
        .hasMessageContaining("append-only");
    assertThatThrownBy(() -> su("DELETE FROM ledger.ledger_events WHERE tenant_id = ?", tenantA))
        .hasMessageContaining("append-only");
    assertThatThrownBy(() -> su("TRUNCATE ledger.ledger_events"))
        .hasMessageContaining("append-only");
  }

  @Test
  void aTenantSeqAndADedupKeyAreEachRecordedOnce() throws SQLException {
    // A partitioned table cannot hold a unique index without the partition key, so the
    // non-partitioned key index carries the per-tenant uniqueness of seq and of dedup_key.
    app(tenantA, key("k1", 7));

    assertThatThrownBy(() -> app(tenantA, key("k2", 7)))
        .hasMessageContaining("ledger_event_keys_tenant_seq");
    assertThatThrownBy(() -> app(tenantA, key("k1", 8)))
        .hasMessageContaining("ledger_event_keys_pkey");
    app(tenantB, key("k1", 7));
    assertThatThrownBy(() -> app(tenantA, "DELETE FROM ledger.ledger_event_keys"))
        .hasMessageContaining("permission denied");
  }

  private static String key(String dedupKey, long seq) {
    return "INSERT INTO ledger.ledger_event_keys (dedup_key, seq) VALUES ('"
        + dedupKey
        + "', "
        + seq
        + ")";
  }

  @Test
  void theLogIsPartitionedByMonthAheadOfTime() throws SQLException {
    assertThat(
            query(
                "SELECT relkind::text FROM pg_class WHERE oid = 'ledger.ledger_events'::regclass"))
        .containsExactly("p");
    su("SELECT ledger.ensure_ledger_events_partitions(?)", "3");
    // The app role may run the maintenance function too (it is SECURITY DEFINER).
    app(tenantA, "SELECT ledger.ensure_ledger_events_partitions(3)");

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
    assertThat(
            query(
                "SELECT relrowsecurity || ',' || relforcerowsecurity FROM pg_class"
                    + " WHERE oid = 'ledger.ledger_events'::regclass"))
        .containsExactly("true,true");
  }

  private static String insert(long seq, String type) {
    return "INSERT INTO ledger.ledger_events (event_id, seq, type, aggregate_type, aggregate_id,"
        + " payload) VALUES (gen_random_uuid(), "
        + seq
        + ", '"
        + type
        + "', 'transaction', 'txn_1', '{\"a\":1}')";
  }

  private static void app(String tenant, String sql) throws SQLException {
    try (Connection c = appConnection(tenant);
        PreparedStatement ps = c.prepareStatement(sql)) {
      ps.execute();
    }
  }

  private static List<String> appQuery(String tenant, String sql) throws SQLException {
    try (Connection c = appConnection(tenant);
        PreparedStatement ps = c.prepareStatement(sql);
        ResultSet rs = ps.executeQuery()) {
      List<String> rows = new ArrayList<>();
      while (rs.next()) {
        rows.add(rs.getString(1));
      }
      return rows;
    }
  }

  private static Connection appConnection(String tenant) throws SQLException {
    Connection c =
        DriverManager.getConnection(
            LedgerContainers.jdbcUrl(), LedgerContainers.APP_USER, LedgerContainers.APP_PASSWORD);
    try (PreparedStatement bind =
        c.prepareStatement("SELECT set_config('app.tenant_id', ?, false)")) {
      bind.setString(1, tenant);
      bind.execute();
    }
    return c;
  }

  private static void su(String sql, String... args) throws SQLException {
    try (Connection c = LedgerContainers.superuserConnection();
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

  private static List<String> query(String sql) {
    try (Connection c = LedgerContainers.superuserConnection();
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
