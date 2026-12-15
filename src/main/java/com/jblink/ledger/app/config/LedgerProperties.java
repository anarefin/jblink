package com.jblink.ledger.app.config;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Top-level {@code ledger.*} settings (09 §1). Areas such as {@code ledger.queue} or {@code
 * ledger.security} get their own validated records in the module that owns them.
 *
 * @param projectName {@code ledger.project-name} ({@code JBLINK_PROJECT_NAME})
 * @param command the CLI command to run instead of serving (09 §5): {@code migrate} or {@code
 *     verify-chain}; {@code null} to start the API and workers. {@code reindex} was removed with
 *     search (jledger ticket 04) and is refused at start-up
 * @param migrateOnStartup {@code ledger.migrate-on-startup} ({@code LEDGER_MIGRATE_ON_STARTUP}):
 *     apply the Flyway migrations (as {@code spring.flyway.user}) before serving, instead of a
 *     separate {@code --ledger.command=migrate} job; off by default
 */
@Validated
@ConfigurationProperties("ledger")
public record LedgerProperties(
    @DefaultValue("ledger") @NotBlank String projectName,
    @Pattern(
            regexp = "migrate|verify-chain",
            message =
                "is not a supported command (supported: migrate, verify-chain;"
                    + " reindex was removed with Typesense search)")
        @Nullable String command,
    @DefaultValue("false") boolean migrateOnStartup) {

  public static final String MIGRATE = "migrate";

  public static final String VERIFY_CHAIN = "verify-chain";

  public boolean isMigrate() {
    return MIGRATE.equals(command);
  }

  public boolean isVerifyChain() {
    return VERIFY_CHAIN.equals(command);
  }
}
