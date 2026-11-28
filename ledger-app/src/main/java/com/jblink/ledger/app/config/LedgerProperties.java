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
 * @param projectName {@code ledger.project-name} ({@code BLNK_PROJECT_NAME})
 * @param command the CLI command to run instead of serving ({@code --ledger.command=migrate}, 09
 *     §5); {@code null} to start the API and workers
 */
@Validated
@ConfigurationProperties("ledger")
public record LedgerProperties(
    @DefaultValue("ledger") @NotBlank String projectName,
    @Pattern(regexp = "migrate", message = "is not a supported command (supported: migrate)")
        @Nullable String command) {

  public static final String MIGRATE = "migrate";

  public boolean isMigrate() {
    return MIGRATE.equals(command);
  }
}
