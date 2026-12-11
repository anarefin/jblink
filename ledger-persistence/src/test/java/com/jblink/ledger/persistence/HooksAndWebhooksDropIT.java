package com.jblink.ledger.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import com.jblink.ledger.testsupport.LedgerContainers;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * jledger ticket 03 (Q13): V103.1 drops the {@code hooks} table and the tenant webhook columns, and
 * deletes the outbox rows of the removed WEBHOOK and HOOK types, so no relay meets a type it can no
 * longer deliver. Internal work (ENQUEUE) is kept.
 */
class HooksAndWebhooksDropIT {

  @TempDir Path before;

  @Test
  void theMigrationDropsHooksAndWebhookSettingsAndTheirPendingEvents()
      throws SQLException, IOException {
    String url = LedgerContainers.createEmptyDatabase("drop_hooks_webhooks");
    try (Stream<Path> files = Files.list(MigrationOrderIT.MIGRATIONS)) {
      for (Path f : files.toList()) {
        if (!f.getFileName().toString().startsWith("V103.")) {
          Files.copy(f, before.resolve(f.getFileName()));
        }
      }
    }
    flyway(url).locations("filesystem:" + before.toAbsolutePath()).load().migrate();
    try (Connection c = superuser(url);
        Statement s = c.createStatement()) {
      s.execute(
          "INSERT INTO ledger.tenants (tenant_id, name, webhook_url, webhook_secret)"
              + " VALUES ('tnt_a', 'A', 'https://example.test/hook', 'sealed')");
      s.execute(
          "INSERT INTO ledger.hooks (tenant_id, hook_id, name, url, type)"
              + " VALUES ('tnt_a', 'hook_1', 'h', 'https://example.test/h', 'PRE_TRANSACTION')");
      s.execute(
          "INSERT INTO ledger.outbox_events"
              + " (tenant_id, event_type, aggregate_type, aggregate_id, payload, status) VALUES"
              + " ('tnt_a', 'WEBHOOK', 'transaction', 'txn_1', '{}', 'pending'),"
              + " ('tnt_a', 'WEBHOOK', 'transaction', 'txn_2', '{}', 'completed'),"
              + " ('tnt_a', 'HOOK', 'hook', 'txn_1', '{}', 'failed'),"
              + " ('tnt_a', 'ENQUEUE', 'balance', 'bln_1', '{}', 'pending')");
    }

    flyway(url).load().migrate();

    try (Connection c = superuser(url)) {
      assertThat(strings(c, "SELECT to_regclass('ledger.hooks')::text"))
          .containsExactly((String) null);
      assertThat(
              strings(
                  c,
                  "SELECT column_name FROM information_schema.columns WHERE table_schema = 'ledger'"
                      + " AND table_name = 'tenants' AND column_name LIKE 'webhook%'"))
          .isEmpty();
      assertThat(strings(c, "SELECT event_type FROM ledger.outbox_events ORDER BY id"))
          .containsExactly("ENQUEUE");
    }
  }

  private static List<String> strings(Connection c, String sql) throws SQLException {
    List<String> rows = new ArrayList<>();
    try (Statement s = c.createStatement();
        ResultSet rs = s.executeQuery(sql)) {
      while (rs.next()) {
        rows.add(rs.getString(1));
      }
    }
    return rows;
  }

  private static Connection superuser(String url) throws SQLException {
    PostgreSQLContainer pg = LedgerContainers.postgres();
    return DriverManager.getConnection(url, pg.getUsername(), pg.getPassword());
  }

  private static org.flywaydb.core.api.configuration.FluentConfiguration flyway(String url) {
    return Flyway.configure()
        .dataSource(url, LedgerContainers.OWNER_USER, LedgerContainers.OWNER_PASSWORD)
        .schemas("ledger")
        .defaultSchema("ledger")
        .createSchemas(true)
        .locations("classpath:db/migration")
        .placeholders(LedgerContainers.flywayPlaceholders())
        .outOfOrder(true);
  }
}
