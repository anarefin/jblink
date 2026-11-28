package com.jblink.ledger.app.runner;

import com.jblink.ledger.app.config.LedgerProperties;
import org.flywaydb.core.api.output.MigrateResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.flyway.autoconfigure.FlywayMigrationStrategy;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Flyway runs under {@code --ledger.command=migrate} (09 §5), a dedicated job that applies the
 * migrations as {@code ledger_owner} before the API starts, or at start-up when {@code
 * ledger.migrate-on-startup=true} (docker compose). Either way Flyway connects as {@code
 * spring.flyway.user}, and the API and workers connect as {@code ledger_app}, which cannot run DDL.
 * Roll forward only; {@code migrate down} is not ported.
 */
@Configuration(proxyBeanMethods = false)
public class MigrationConfiguration {

  private static final Logger log = LoggerFactory.getLogger(MigrationConfiguration.class);

  @Bean
  FlywayMigrationStrategy ledgerFlywayMigrationStrategy(LedgerProperties properties) {
    return flyway -> {
      if (properties.isMigrate() || properties.migrateOnStartup()) {
        MigrateResult result = flyway.migrate();
        log.info(
            "Applied {} migration(s); schema version is now {}",
            result.migrationsExecuted,
            result.targetSchemaVersion);
      } else {
        log.info(
            "Skipping database migrations at start-up (set ledger.migrate-on-startup=true or run"
                + " --ledger.command=migrate)");
      }
    };
  }

  @Bean
  ApplicationRunner ledgerCommandRunner(LedgerProperties properties) {
    return args -> {
      if (properties.isMigrate()) {
        // The migration itself ran through the strategy above, before JPA started.
        log.info("Command '{}' finished", LedgerProperties.MIGRATE);
      }
    };
  }
}
