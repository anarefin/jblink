package com.jblink.ledger.testsupport;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/**
 * Jledger 19: runs the {@link InvariantChecker} against a running stack (the compose database)
 * after a load-test run. Gradle task {@code :ledger-test-support:loadTestInvariants}.
 *
 * <p>Environment:
 *
 * <ul>
 *   <li>{@code TENANT_ID} (required): the tenant the run wrote.
 *   <li>{@code UNLIMITED_BALANCES}: comma-separated ids of funding balances posted with
 *       allow_overdraft (no floor).
 *   <li>{@code JDBC_URL}, {@code JDBC_USER}, {@code JDBC_PASSWORD}: a superuser connection (RLS is
 *       bypassed); default the compose postgres on localhost:5432.
 *   <li>{@code CHAIN_VERIFY_URL} and {@code PLATFORM_KEY}: when set, the hash chain is verified
 *       through {@code GET /admin/verify-chain?tenant=}; unset, the chain invariant is skipped.
 *   <li>{@code DRAIN_TIMEOUT_SECONDS}: how long to wait for queued transactions to be processed
 *       before checking (default 300).
 * </ul>
 *
 * <p>Exits 0 when every invariant holds, 1 with the violations otherwise, 2 on a usage error.
 */
public final class LoadTestInvariantMain {

  private LoadTestInvariantMain() {}

  public static void main(String[] args) throws Exception {
    String tenant = envOrNull("TENANT_ID");
    if (tenant == null) {
      System.err.println("TENANT_ID is required");
      System.exit(2);
      return;
    }
    String url = env("JDBC_URL", "jdbc:postgresql://localhost:5432/ledger");
    String user = env("JDBC_USER", "postgres");
    String password = env("JDBC_PASSWORD", "postgres_dev");
    InvariantChecker.ConnectionSource source =
        () -> DriverManager.getConnection(url, user, password);

    long drainTimeout = Long.parseLong(env("DRAIN_TIMEOUT_SECONDS", "300"));
    long pending = awaitDrained(source, tenant, Duration.ofSeconds(drainTimeout));
    System.out.println("queued transactions still unprocessed: " + pending);

    InvariantChecker checker = InvariantChecker.forTenant(tenant).connection(source);
    String unlimited = env("UNLIMITED_BALANCES", "");
    for (String id : java.util.regex.Pattern.compile(",").splitAsStream(unlimited).toList()) {
      if (!id.isBlank()) {
        checker.unlimited(id.trim());
      }
    }
    String chainUrl = envOrNull("CHAIN_VERIFY_URL");
    if (chainUrl != null) {
      String key = env("PLATFORM_KEY", "ledger_platform_dev_key");
      checker.chain(() -> verifyChain(chainUrl, key, tenant));
      System.out.println("hash chain: verifying through " + chainUrl);
    } else {
      System.out.println("hash chain: not checked (chain off for this run)");
    }

    List<String> violations = checker.violations();
    if (pending > 0) {
      violations.add(
          pending + " queued transactions were not processed within " + drainTimeout + "s");
    }
    if (violations.isEmpty()) {
      System.out.println(
          "INVARIANTS HOLD for tenant "
              + tenant
              + ": sum = 0, no floor breach, stored = recomputed"
              + (chainUrl == null ? "" : ", chain verified"));
      System.exit(0);
    }
    System.out.println("INVARIANTS VIOLATED for tenant " + tenant + ":");
    violations.forEach(v -> System.out.println("  " + v));
    System.exit(1);
  }

  /** Waits until every QUEUED row has its processed copy; returns how many are still pending. */
  static long awaitDrained(
      InvariantChecker.ConnectionSource source, String tenant, Duration timeout)
      throws SQLException, InterruptedException {
    Instant deadline = Instant.now().plus(timeout);
    while (true) {
      long pending = pending(source, tenant);
      if (pending == 0 || Instant.now().isAfter(deadline)) {
        return pending;
      }
      System.out.println("waiting for " + pending + " queued transactions to be processed...");
      Thread.sleep(2000);
    }
  }

  private static long pending(InvariantChecker.ConnectionSource source, String tenant)
      throws SQLException {
    try (Connection c = source.open();
        PreparedStatement ps =
            c.prepareStatement(
                "SELECT count(*) FROM ledger.transactions q WHERE q.tenant_id = ?"
                    + " AND q.status = 'QUEUED' AND NOT EXISTS (SELECT 1 FROM"
                    + " ledger.transactions c WHERE c.tenant_id = q.tenant_id"
                    + " AND c.parent_transaction = q.transaction_id)")) {
      ps.setString(1, tenant);
      try (ResultSet rs = ps.executeQuery()) {
        rs.next();
        return rs.getLong(1);
      }
    }
  }

  private static Optional<String> verifyChain(String baseUrl, String key, String tenant) {
    try (HttpClient http = HttpClient.newHttpClient()) {
      HttpRequest request =
          HttpRequest.newBuilder(
                  URI.create(
                      baseUrl + "?tenant=" + URLEncoder.encode(tenant, StandardCharsets.UTF_8)))
              .header("X-Platform-Key", key)
              .timeout(Duration.ofMinutes(5))
              .GET()
              .build();
      HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
      String body = response.body();
      if (response.statusCode() != 200) {
        return Optional.of("verify-chain answered " + response.statusCode() + ": " + body);
      }
      return body.replace(" ", "").contains("\"verified\":true")
          ? Optional.empty()
          : Optional.of(body);
    } catch (Exception e) {
      if (e instanceof InterruptedException) {
        Thread.currentThread().interrupt();
      }
      return Optional.of("verify-chain call failed: " + e);
    }
  }

  private static String env(String name, String fallback) {
    String value = envOrNull(name);
    return value == null ? fallback : value;
  }

  private static @Nullable String envOrNull(String name) {
    String value = System.getenv(name);
    return value == null || value.isBlank() ? null : value;
  }
}
