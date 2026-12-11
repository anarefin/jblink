package com.jblink.ledger.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jblink.ledger.testsupport.LedgerContainers;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The Flyway ordering decision of the 26–40 final review. Migrations are {@code V<ticket>.N}, so
 * tickets built in parallel merge out of numeric order (V29.1 and V35.1 landed before V27.1 and
 * V28.1). A database migrated at such an intermediate point must still catch up, which needs {@code
 * spring.flyway.out-of-order=true}; a fresh database applies them in numeric order and ends with
 * the same schema.
 */
class MigrationOrderIT {

  static final Path MIGRATIONS = Path.of("src/main/resources/db/migration");

  /**
   * Merged into integrate/advanced-features after higher-numbered migrations. V103.1 drops what
   * V27.1 creates, so it can only follow it.
   */
  static final Set<String> MERGED_LATE =
      Set.of(
          "V27.1__hooks.sql",
          "V28.1__balance_monitors.sql",
          "V103.1__drop_hooks_and_webhooks.sql");

  @TempDir Path early;

  @Test
  void aDatabaseMigratedBeforeALowerNumberedMigrationMergedCatchesUpOutOfOrder()
      throws IOException {
    String url = LedgerContainers.createEmptyDatabase("migration_order");
    try (Stream<Path> files = Files.list(MIGRATIONS)) {
      for (Path f : files.toList()) {
        if (!MERGED_LATE.contains(f.getFileName().toString())) {
          Files.copy(f, early.resolve(f.getFileName()));
        }
      }
    }
    flyway(url, "filesystem:" + early.toAbsolutePath(), false).migrate();

    // Without out-of-order the late migrations are refused (validate fails at start-up).
    assertThatThrownBy(() -> flyway(url, "classpath:db/migration", false).migrate())
        .isInstanceOf(FlywayException.class);

    var result = flyway(url, "classpath:db/migration", true).migrate();
    assertThat(result.migrations)
        .extracting(m -> m.version)
        .containsExactlyInAnyOrder("27.1", "28.1", "103.1");
    assertThat(flyway(url, "classpath:db/migration", true).info().pending()).isEmpty();
    assertThat(List.of(flyway(url, "classpath:db/migration", true).info().applied()))
        .allMatch(m -> m.getState().isApplied());
  }

  private static Flyway flyway(String url, String location, boolean outOfOrder) {
    return Flyway.configure()
        .dataSource(url, LedgerContainers.OWNER_USER, LedgerContainers.OWNER_PASSWORD)
        .schemas("ledger")
        .defaultSchema("ledger")
        .createSchemas(true)
        .locations(location)
        .placeholders(LedgerContainers.flywayPlaceholders())
        .outOfOrder(outOfOrder)
        .load();
  }
}
