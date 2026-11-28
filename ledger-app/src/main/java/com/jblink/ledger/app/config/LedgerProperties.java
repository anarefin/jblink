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
 * @param command the CLI command to run instead of serving (09 §5): {@code migrate}, or {@code
 *     create-tenant --name=<name> [--master-key-out=<file>]}, {@code reindex [--tenant=<id>]
 *     [--batch-size=<n>]}, or {@code verify-chain [--tenant=<id>]}; {@code null} to start the API
 *     and workers
 * @param migrateOnStartup {@code ledger.migrate-on-startup} ({@code LEDGER_MIGRATE_ON_STARTUP}):
 *     apply the Flyway migrations (as {@code spring.flyway.user}) before serving, instead of a
 *     separate {@code --ledger.command=migrate} job; off by default
 */
@Validated
@ConfigurationProperties("ledger")
public record LedgerProperties(
    @DefaultValue("ledger") @NotBlank String projectName,
    @Pattern(
            regexp = "migrate|create-tenant|reindex|verify-chain",
            message =
                "is not a supported command (supported: migrate, create-tenant, reindex,"
                    + " verify-chain)")
        @Nullable String command,
    @DefaultValue("false") boolean migrateOnStartup) {

  public static final String MIGRATE = "migrate";

  public static final String CREATE_TENANT = "create-tenant";

  public static final String REINDEX = "reindex";

  public static final String VERIFY_CHAIN = "verify-chain";

  public boolean isMigrate() {
    return MIGRATE.equals(command);
  }

  public boolean isCreateTenant() {
    return CREATE_TENANT.equals(command);
  }

  public boolean isReindex() {
    return REINDEX.equals(command);
  }

  public boolean isVerifyChain() {
    return VERIFY_CHAIN.equals(command);
  }
}
