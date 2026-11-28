package com.jblink.ledger.app.runner;

import static org.assertj.core.api.Assertions.assertThat;

import com.jblink.ledger.LedgerApplication;
import com.jblink.ledger.testsupport.LedgerContainers;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;

/** 09 §5: {@code --ledger.command=migrate} applies Flyway as ledger_owner and serves nothing. */
class MigrateCommandIT {

  @Test
  void migrateCommandAppliesTheBaselineToAnEmptyDatabaseWithoutAWebServer() throws Exception {
    String url = LedgerContainers.createEmptyDatabase("migrate_command_it");

    try (ConfigurableApplicationContext context =
        SpringApplication.run(
            LedgerApplication.class,
            "--ledger.command=migrate",
            "--spring.datasource.url=" + url,
            "--spring.datasource.username=" + LedgerContainers.APP_USER,
            "--spring.datasource.password=" + LedgerContainers.APP_PASSWORD,
            "--spring.data.redis.url=" + LedgerContainers.redisUrl(),
            "--spring.flyway.user=" + LedgerContainers.OWNER_USER,
            "--spring.flyway.password=" + LedgerContainers.OWNER_PASSWORD,
            "--spring.flyway.placeholders.app_password=" + LedgerContainers.APP_PASSWORD,
            "--spring.flyway.placeholders.admin_password=" + LedgerContainers.ADMIN_PASSWORD)) {

      assertThat(context).isNotInstanceOf(WebServerApplicationContext.class);
    }

    try (Connection c =
            DriverManager.getConnection(
                url, LedgerContainers.OWNER_USER, LedgerContainers.OWNER_PASSWORD);
        ResultSet rs =
            c.createStatement()
                .executeQuery(
                    "SELECT version, installed_by FROM ledger.flyway_schema_history"
                        + " WHERE success ORDER BY installed_rank")) {
      List<String> applied = new ArrayList<>();
      while (rs.next()) {
        applied.add(rs.getString(1) + "@" + rs.getString(2));
      }
      assertThat(applied).contains("1@ledger_owner");
    }
  }
}
