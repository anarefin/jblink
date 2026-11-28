package com.jblink.ledger.testsupport;

import java.util.Map;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistrar;

/**
 * Points a Spring Boot test at the shared {@link LedgerContainers}. Flyway has already run as
 * {@code ledger_owner}; the application connects as the runtime role {@code ledger_app} (never the
 * container superuser, which bypasses RLS).
 *
 * <p>Use with {@code @Import(LedgerContainersConfiguration.class)}.
 */
@TestConfiguration(proxyBeanMethods = false)
public class LedgerContainersConfiguration {

  @Bean
  static DynamicPropertyRegistrar ledgerContainerProperties() {
    LedgerContainers.startAndMigrate();
    return registry -> {
      registry.add("spring.datasource.url", LedgerContainers::jdbcUrl);
      registry.add("spring.datasource.username", () -> LedgerContainers.APP_USER);
      registry.add("spring.datasource.password", () -> LedgerContainers.APP_PASSWORD);
      // Many cached test contexts share one PostgreSQL: keep each pool small.
      registry.add("spring.datasource.hikari.minimum-idle", () -> "1");
      registry.add("spring.datasource.hikari.maximum-pool-size", () -> "8");
      registry.add("ledger.datasource.admin.maximum-pool-size", () -> "2");
      registry.add("ledger.datasource.admin.username", () -> LedgerContainers.ADMIN_USER);
      registry.add("ledger.datasource.admin.password", () -> LedgerContainers.ADMIN_PASSWORD);
      registry.add("spring.data.redis.url", LedgerContainers::redisUrl);
      registry.add("spring.flyway.user", () -> LedgerContainers.OWNER_USER);
      registry.add("spring.flyway.password", () -> LedgerContainers.OWNER_PASSWORD);
      for (Map.Entry<String, String> p : LedgerContainers.flywayPlaceholders().entrySet()) {
        registry.add("spring.flyway.placeholders." + p.getKey(), p::getValue);
      }
    };
  }
}
