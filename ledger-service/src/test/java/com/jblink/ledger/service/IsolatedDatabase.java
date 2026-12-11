package com.jblink.ledger.service;

import com.jblink.ledger.testsupport.LedgerContainers;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistrar;

/**
 * Points a Spring Boot test at a fresh, migrated database of its own in the shared PostgreSQL
 * container, for tests whose subject is the whole ledger (self-reconciliation, invariants): the
 * shared {@code ledger} database holds every other test's rows.
 *
 * <p>Use with {@code @Import(IsolatedDatabase.class)} instead of {@code
 * LedgerContainersConfiguration}. Each Spring context gets a new database; combine with
 * {@code @DirtiesContext(classMode = BEFORE_EACH_TEST_METHOD)} for one database per test.
 */
@TestConfiguration(proxyBeanMethods = false)
public class IsolatedDatabase {

  private static final AtomicInteger NEXT = new AtomicInteger();
  private static volatile String current = LedgerContainers.DATABASE;

  @Bean
  static DynamicPropertyRegistrar isolatedDatabaseProperties() {
    String name = "isolated_" + ProcessHandle.current().pid() + "_" + NEXT.incrementAndGet();
    String url = LedgerContainers.createMigratedDatabase(name);
    current = name;
    return registry -> {
      registry.add("spring.datasource.url", () -> url);
      registry.add("spring.datasource.username", () -> LedgerContainers.APP_USER);
      registry.add("spring.datasource.password", () -> LedgerContainers.APP_PASSWORD);
      registry.add("spring.datasource.hikari.minimum-idle", () -> "1");
      registry.add("spring.datasource.hikari.maximum-pool-size", () -> "4");
      registry.add("spring.data.redis.url", LedgerContainers::redisUrl);
      registry.add("spring.flyway.user", () -> LedgerContainers.OWNER_USER);
      registry.add("spring.flyway.password", () -> LedgerContainers.OWNER_PASSWORD);
      for (Map.Entry<String, String> p : LedgerContainers.flywayPlaceholders().entrySet()) {
        registry.add("spring.flyway.placeholders." + p.getKey(), p::getValue);
      }
    };
  }

  /** A superuser connection to the database of the most recently created context. */
  public static Connection superuserConnection() throws SQLException {
    return DriverManager.getConnection(
        LedgerContainers.jdbcUrl(current),
        LedgerContainers.postgres().getUsername(),
        LedgerContainers.postgres().getPassword());
  }
}
