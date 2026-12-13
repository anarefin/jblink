package com.jblink.ledger.queue.support;

import com.jblink.ledger.testsupport.LedgerContainers;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.test.context.DynamicPropertyRegistrar;

/**
 * A migrated database of its own for a test class whose assertions cover ledger-wide state (the
 * hash chain, EOD business dates, the self-reconciliation's last fire): the ledger has one of each,
 * so such a class cannot share the {@link LedgerContainers} database with the others. Declare
 * {@link #registrar} as a static {@code @Bean} instead of importing {@code
 * LedgerContainersConfiguration}, with {@code spring.flyway.enabled=false} (it is migrated here).
 */
public final class OwnDatabase {

  private static final Map<String, String> URLS = new ConcurrentHashMap<>();

  private OwnDatabase() {}

  /** The JDBC URL of database {@code name}, created and migrated on first use. */
  public static String url(String name) {
    return URLS.computeIfAbsent(name, LedgerContainers::createMigratedDatabase);
  }

  /** Points the application at database {@code name}, as the runtime role. */
  public static DynamicPropertyRegistrar registrar(String name) {
    String url = url(name);
    return registry -> {
      registry.add("spring.datasource.url", () -> url);
      registry.add("spring.datasource.username", () -> LedgerContainers.APP_USER);
      registry.add("spring.datasource.password", () -> LedgerContainers.APP_PASSWORD);
      registry.add("spring.datasource.hikari.minimum-idle", () -> "1");
      registry.add("spring.datasource.hikari.maximum-pool-size", () -> "8");
      registry.add("spring.data.redis.url", LedgerContainers::redisUrl);
    };
  }

  /** A connection to database {@code name} as the container superuser (bypasses the grants). */
  public static Connection superuser(String name) throws SQLException {
    var postgres = LedgerContainers.postgres();
    return DriverManager.getConnection(url(name), postgres.getUsername(), postgres.getPassword());
  }

  /**
   * Runs {@code deletes} and empties the event log of database {@code name}, past the append-only
   * guards, in one transaction. It holds the event counter meanwhile, so the background event
   * sequencer (ADR 0006) cannot move an earlier test's event from the inbox to the log between two
   * of the deletes: that event would survive, and its key would drop the next test's event as a
   * replay.
   */
  public static void reset(String name, String... deletes) throws SQLException {
    try (Connection c = superuser(name);
        Statement st = c.createStatement()) {
      c.setAutoCommit(false);
      st.execute("SET LOCAL session_replication_role = replica");
      st.execute("LOCK TABLE ledger.ledger_event_counters IN EXCLUSIVE MODE");
      for (String delete : deletes) {
        st.execute(delete);
      }
      st.execute("DELETE FROM ledger.ledger_events");
      st.execute("DELETE FROM ledger.ledger_event_keys");
      st.execute("DELETE FROM ledger.ledger_event_inbox");
      c.commit();
    }
  }
}
