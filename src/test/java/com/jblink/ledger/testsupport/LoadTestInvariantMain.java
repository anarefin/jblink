package com.jblink.ledger.testsupport;

import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import javax.net.ssl.KeyManager;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import org.jspecify.annotations.Nullable;

/**
 * Jledger 19: runs the {@link InvariantChecker} over the whole ledger of a running stack (the
 * compose database) after a load-test run. Gradle task {@code
 * :ledger-test-support:loadTestInvariants}.
 *
 * <p>Environment:
 *
 * <ul>
 *   <li>{@code UNLIMITED_BALANCES}: comma-separated ids of funding balances posted with
 *       allow_overdraft (no floor).
 *   <li>{@code JDBC_URL}, {@code JDBC_USER}, {@code JDBC_PASSWORD}: a connection that can read the
 *       ledger schema; default the compose postgres superuser on localhost:5432.
 *   <li>{@code CHAIN_VERIFY_URL}: when set, the hash chain is verified through {@code GET
 *       /admin/verify-chain} on the mTLS proxy (ADR 0005), as the caller whose client certificate
 *       and key are in the PKCS#12 file {@code CLIENT_P12} (password {@code CLIENT_P12_PASSWORD},
 *       default {@code changeit}; it needs the admin role), trusting the PEM CA {@code CA_CERT}.
 *       Unset, the chain invariant is skipped.
 *   <li>{@code DRAIN_TIMEOUT_SECONDS}: how long to wait for queued transactions to be processed,
 *       and for the event sequencer to empty its inbox (ADR 0006), before checking (default 300).
 * </ul>
 *
 * <p>Exits 0 when every invariant holds, 1 with the violations otherwise, 2 on an error.
 */
public final class LoadTestInvariantMain {

  private LoadTestInvariantMain() {}

  public static void main(String[] args) throws Exception {
    System.exit(check() ? 0 : 1);
  }

  /** Checks the ledger and prints the outcome; true when every invariant holds. */
  private static boolean check() throws Exception {
    String url = env("JDBC_URL", "jdbc:postgresql://localhost:5432/ledger");
    String user = env("JDBC_USER", "postgres");
    String password = env("JDBC_PASSWORD", "postgres_dev");
    InvariantChecker.ConnectionSource source =
        () -> DriverManager.getConnection(url, user, password);

    long drainTimeout = Long.parseLong(env("DRAIN_TIMEOUT_SECONDS", "300"));
    long pending = awaitDrained(source, Duration.ofSeconds(drainTimeout));
    System.out.println("queued transactions still unprocessed: " + pending);

    long unsequenced = awaitSequenced(source, Duration.ofSeconds(drainTimeout));
    System.out.println("events still waiting for their seq: " + unsequenced);

    InvariantChecker checker = InvariantChecker.forLedger().connection(source).eventFeed();
    String unlimited = env("UNLIMITED_BALANCES", "");
    for (String id : java.util.regex.Pattern.compile(",").splitAsStream(unlimited).toList()) {
      if (!id.isBlank()) {
        checker.unlimited(id.trim());
      }
    }
    String chainUrl = envOrNull("CHAIN_VERIFY_URL");
    if (chainUrl != null) {
      HttpClient http = mtlsClient();
      long unsealed = awaitSealed(source, Duration.ofSeconds(drainTimeout));
      System.out.println("rows not yet sealed into the hash chain: " + unsealed);
      checker.chain(() ->
          unsealed > 0
              ? Optional.of(unsealed + " rows were not sealed within " + drainTimeout + "s")
              : verifyChain(http, chainUrl));
      System.out.println("hash chain: verifying through " + chainUrl);
    } else {
      System.out.println("hash chain: not checked (chain off for this run)");
    }

    List<String> violations = checker.violations();
    if (unsequenced > 0) {
      violations.add(unsequenced + " events did not get their seq within " + drainTimeout + "s");
    }
    if (pending > 0) {
      violations.add(
          pending + " queued transactions were not processed within " + drainTimeout + "s");
    }
    if (violations.isEmpty()) {
      System.out.println(
          "INVARIANTS HOLD: sum = 0, no floor breach, stored = recomputed, event seqs gap-free"
              + (chainUrl == null ? "" : ", chain verified"));
      return true;
    }
    System.out.println("INVARIANTS VIOLATED:");
    violations.forEach(v -> System.out.println("  " + v));
    return false;
  }

  /** Waits until every QUEUED row has its processed copy; returns how many are still pending. */
  static long awaitDrained(InvariantChecker.ConnectionSource source, Duration timeout)
      throws SQLException, InterruptedException {
    Instant deadline = Instant.now().plus(timeout);
    while (true) {
      long pending = pending(source);
      if (pending == 0 || Instant.now().isAfter(deadline)) {
        return pending;
      }
      System.out.println("waiting for " + pending + " queued transactions to be processed...");
      Thread.sleep(2000);
    }
  }

  /** Waits until the event sequencer has emptied its inbox; returns how many events still wait. */
  static long awaitSequenced(InvariantChecker.ConnectionSource source, Duration timeout)
      throws SQLException, InterruptedException {
    Instant deadline = Instant.now().plus(timeout);
    while (true) {
      long waiting = count(source, "SELECT count(*) FROM ledger.ledger_event_inbox");
      if (waiting == 0 || Instant.now().isAfter(deadline)) {
        return waiting;
      }
      System.out.println("waiting for " + waiting + " events to get their seq...");
      Thread.sleep(1000);
    }
  }

  /** Waits until the hash-chain sealer has sealed every row; returns how many are not. */
  static long awaitSealed(InvariantChecker.ConnectionSource source, Duration timeout)
      throws SQLException, InterruptedException {
    Instant deadline = Instant.now().plus(timeout);
    while (true) {
      long unsealed =
          count(source, "SELECT count(*) FROM ledger.transactions WHERE chain_seq IS NULL");
      if (unsealed == 0 || Instant.now().isAfter(deadline)) {
        return unsealed;
      }
      System.out.println("waiting for " + unsealed + " rows to be sealed into the hash chain...");
      Thread.sleep(5000);
    }
  }

  private static long count(InvariantChecker.ConnectionSource source, String sql)
      throws SQLException {
    try (Connection c = source.open();
        PreparedStatement ps = c.prepareStatement(sql);
        ResultSet rs = ps.executeQuery()) {
      rs.next();
      return rs.getLong(1);
    }
  }

  private static long pending(InvariantChecker.ConnectionSource source) throws SQLException {
    return count(
        source,
        "SELECT count(*) FROM ledger.transactions q WHERE q.status = 'QUEUED' AND NOT EXISTS"
            + " (SELECT 1 FROM ledger.transactions c WHERE c.parent_transaction = q.transaction_id)");
  }

  /**
   * An HTTP client that presents {@code CLIENT_P12} and trusts {@code CA_CERT} (the dev
   * certificates from {@code scripts/dev-certs.sh}); without them, the JDK defaults.
   */
  static HttpClient mtlsClient() throws Exception {
    String p12 = envOrNull("CLIENT_P12");
    String ca = envOrNull("CA_CERT");
    if (p12 == null && ca == null) {
      return HttpClient.newHttpClient();
    }
    KeyManager @Nullable [] keys = null;
    if (p12 != null) {
      char[] password = env("CLIENT_P12_PASSWORD", "changeit").toCharArray();
      KeyStore keyStore = KeyStore.getInstance("PKCS12");
      try (InputStream in = Files.newInputStream(Path.of(p12))) {
        keyStore.load(in, password);
      }
      KeyManagerFactory kmf =
          KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
      kmf.init(keyStore, password);
      keys = kmf.getKeyManagers();
    }
    TrustManager @Nullable [] trust = null;
    if (ca != null) {
      KeyStore trustStore = KeyStore.getInstance(KeyStore.getDefaultType());
      trustStore.load(null, null);
      try (InputStream in = Files.newInputStream(Path.of(ca))) {
        int i = 0;
        for (Certificate cert : CertificateFactory.getInstance("X.509").generateCertificates(in)) {
          trustStore.setCertificateEntry("ca-" + i++, cert);
        }
      }
      TrustManagerFactory tmf =
          TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
      tmf.init(trustStore);
      trust = tmf.getTrustManagers();
    }
    SSLContext tls = SSLContext.getInstance("TLS");
    tls.init(keys, trust, null);
    return HttpClient.newBuilder().sslContext(tls).build();
  }

  /**
   * {@code GET /admin/verify-chain}: the flat {@code ChainVerificationResponse} ({@code verified},
   * {@code last_seq}, {@code head_hash}, {@code broken_seq}, ...). Empty when verified.
   */
  private static Optional<String> verifyChain(HttpClient http, String url) {
    try {
      HttpRequest request =
          HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofMinutes(5)).GET().build();
      HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
      String body = response.body();
      if (response.statusCode() != 200) {
        return Optional.of("verify-chain answered " + response.statusCode() + ": " + body);
      }
      return VERIFIED.matcher(body).find() ? Optional.empty() : Optional.of(body);
    } catch (Exception e) {
      if (e instanceof InterruptedException) {
        Thread.currentThread().interrupt();
      }
      return Optional.of("verify-chain call failed: " + e);
    }
  }

  private static final java.util.regex.Pattern VERIFIED =
      java.util.regex.Pattern.compile("\"verified\"\\s*:\\s*true");

  private static String env(String name, String fallback) {
    String value = envOrNull(name);
    return value == null ? fallback : value;
  }

  private static @Nullable String envOrNull(String name) {
    String value = System.getenv(name);
    return value == null || value.isBlank() ? null : value;
  }
}
