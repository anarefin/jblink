package com.jblink.ledger.testsupport;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Map;
import java.util.stream.Stream;
import org.flywaydb.core.Flyway;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.lifecycle.Startables;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * Singleton {@code postgres:18} and {@code redis:8} containers shared by every integration test in
 * a JVM. {@link #startAndMigrate()} provisions {@code ledger_owner} and applies the Flyway
 * migrations as that role, exactly as the compose migrate job does.
 */
public final class LedgerContainers {

  public static final String DATABASE = "ledger";
  public static final String OWNER_USER = "ledger_owner";
  public static final String OWNER_PASSWORD = "owner-test-secret";
  public static final String APP_USER = "ledger_app";
  public static final String APP_PASSWORD = "app-test-secret";
  public static final String ADMIN_USER = "ledger_admin";
  public static final String ADMIN_PASSWORD = "admin-test-secret";

  private static final PostgreSQLContainer POSTGRES =
      new PostgreSQLContainer("postgres:18")
          .withDatabaseName(DATABASE)
          .withCommand("postgres", "-c", "max_connections=300");

  private static final GenericContainer<?> REDIS =
      new GenericContainer<>("redis:8").withExposedPorts(6379);

  private static boolean migrated;

  private LedgerContainers() {}

  /** Starts both containers (once per JVM) and migrates the {@code ledger} database. */
  public static synchronized void startAndMigrate() {
    if (migrated) {
      return;
    }
    Startables.deepStart(Stream.of(POSTGRES, REDIS)).join();
    bootstrapOwner(DATABASE);
    flyway(jdbcUrl()).migrate();
    migrated = true;
  }

  /** Creates an empty database owned by {@code ledger_owner}, for tests of the migrate command. */
  public static String createEmptyDatabase(String name) {
    startAndMigrate();
    execute("CREATE DATABASE " + name + " OWNER " + OWNER_USER);
    return jdbcUrl(name);
  }

  /** Creates a database owned by {@code ledger_owner} with every migration applied, and no rows. */
  public static String createMigratedDatabase(String name) {
    String url = createEmptyDatabase(name);
    flyway(url).migrate();
    return url;
  }

  public static String jdbcUrl() {
    return jdbcUrl(DATABASE);
  }

  public static String jdbcUrl(String database) {
    return "jdbc:postgresql://%s:%d/%s"
        .formatted(
            POSTGRES.getHost(),
            POSTGRES.getMappedPort(PostgreSQLContainer.POSTGRESQL_PORT),
            database);
  }

  public static String redisUrl() {
    return "redis://%s:%d".formatted(REDIS.getHost(), REDIS.getMappedPort(6379));
  }

  /** Flyway placeholders required by the V1 baseline. */
  public static Map<String, String> flywayPlaceholders() {
    return Map.of("app_password", APP_PASSWORD, "admin_password", ADMIN_PASSWORD);
  }

  /** A connection as the container superuser (bypasses RLS: never use it to test isolation). */
  public static Connection superuserConnection() throws SQLException {
    return DriverManager.getConnection(jdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
  }

  /**
   * The running PostgreSQL container, for tests that need its own tools ({@code pg_dump}, {@code
   * psql}) through {@code docker exec}.
   */
  public static PostgreSQLContainer postgres() {
    startAndMigrate();
    return POSTGRES;
  }

  private static Flyway flyway(String url) {
    return Flyway.configure()
        .dataSource(url, OWNER_USER, OWNER_PASSWORD)
        .schemas("ledger")
        .defaultSchema("ledger")
        .createSchemas(true)
        .locations("classpath:db/migration")
        .placeholders(flywayPlaceholders())
        .outOfOrder(true) // as spring.flyway.out-of-order in application.yml
        .load();
  }

  private static void bootstrapOwner(String database) {
    String sql =
        readResource("/db/bootstrap/ledger_owner.sql")
            .replace("${owner_password}", OWNER_PASSWORD)
            .replace("${database}", database);
    execute(sql);
  }

  private static void execute(String sql) {
    try (Connection c = superuserConnection();
        Statement s = c.createStatement()) {
      s.execute(sql);
    } catch (SQLException e) {
      throw new IllegalStateException("bootstrap SQL failed", e);
    }
  }

  private static String readResource(String path) {
    try (InputStream in = LedgerContainers.class.getResourceAsStream(path)) {
      if (in == null) {
        throw new IllegalStateException("missing resource " + path);
      }
      return new String(in.readAllBytes(), StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
