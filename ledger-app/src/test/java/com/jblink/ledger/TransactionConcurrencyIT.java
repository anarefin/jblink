package com.jblink.ledger;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;

import com.jblink.ledger.testsupport.LedgerContainers;
import io.restassured.http.ContentType;
import io.restassured.response.Response;
import io.restassured.specification.RequestSpecification;
import java.math.BigInteger;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;

/**
 * CG-1 under load (10 §4 concurrency row, 04 §2): many virtual threads against PostgreSQL and Redis
 * through the HTTP API. Ports the concurrent sync scenarios of Jblink {@code
 * api/transaction_api_test.go} and {@code transaction_core_coverage_test.go}.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "ledger.security.platform-admin-key=" + TransactionConcurrencyIT.PLATFORM_KEY,
      "ledger.tenancy.master-key-bcrypt-cost=4",
      "ledger.transaction.lock-wait-timeout=500ms",
      "spring.datasource.hikari.maximum-pool-size=16"
    })
@Import(com.jblink.ledger.testsupport.LedgerContainersConfiguration.class)
class TransactionConcurrencyIT {

  static final String PLATFORM_KEY = "platform-it-key-concurrency-0123";

  @LocalServerPort int port;

  String master;
  String ledger;

  @BeforeEach
  void tenant() {
    master = TestTenants.create(port, PLATFORM_KEY).get("master_key");
    ledger =
        as().body(Map.of("name", "ops"))
            .post("/ledgers")
            .then()
            .statusCode(201)
            .extract()
            .path("ledger_id");
  }

  // No double spend: funds for exactly 7 debits of 3.00 out of 21.50; 40 racing requests.
  @Test
  @Timeout(value = 2, unit = TimeUnit.MINUTES)
  void concurrentDebitsNeverSpendMoreThanTheFunds() throws Exception {
    String src = balance();
    String dst = balance();
    assertThat(post(transfer("@World", src, 21.50, true)).statusCode()).isEqualTo(201);

    List<Integer> statuses = race(40, i -> retryingWhileLocked(transfer(src, dst, 3.00, false)));

    assertThat(statuses).containsOnly(201, 400);
    assertThat(statuses.stream().filter(s -> s == 201)).hasSize(7);
    assertThat(balanceOf(src)).isEqualTo(BigInteger.valueOf(2150 - 7 * 300));
    assertThat(balanceOf(dst)).isEqualTo(BigInteger.valueOf(7 * 300));
    assertThat(appliedInto(dst)).isEqualTo(BigInteger.valueOf(7 * 300));
  }

  // Deadlock freedom: A->B and B->A at once all complete.
  @Test
  @Timeout(value = 2, unit = TimeUnit.MINUTES)
  void crossingPairsNeverDeadlock() throws Exception {
    String a = balance();
    String b = balance();

    List<Integer> statuses =
        race(
            40,
            i ->
                retryingWhileLocked(
                    i % 2 == 0 ? transfer(a, b, 1.00, true) : transfer(b, a, 1.00, true)));

    assertThat(statuses).containsOnly(201);
    assertThat(balanceOf(a)).isZero();
    assertThat(balanceOf(b)).isZero();
    assertThat(versionOf(a)).isEqualTo(41);
  }

  // Hot destination: no lost update; every 423 carries Retry-After; balance = sum of APPLIED rows.
  @Test
  @Timeout(value = 2, unit = TimeUnit.MINUTES)
  void creditsIntoOneHotDestinationLoseNoUpdates() throws Exception {
    String hot = balance();
    List<String> sources = new ArrayList<>();
    for (int i = 0; i < 60; i++) {
      sources.add(balance());
    }

    List<Response> responses =
        raceResponses(60, i -> post(transfer(sources.get(i), hot, 1.25, true)));

    long applied = responses.stream().filter(r -> r.statusCode() == 201).count();
    for (Response r : responses) {
      assertThat(r.statusCode()).isIn(201, 423);
      if (r.statusCode() == 423) {
        assertThat(r.header("Retry-After")).isEqualTo("1");
      }
    }
    assertThat(applied).isPositive();
    assertThat(balanceOf(hot)).isEqualTo(BigInteger.valueOf(125 * applied));
    assertThat(appliedInto(hot)).isEqualTo(balanceOf(hot));
    assertThat(versionOf(hot)).isEqualTo(1 + applied);
  }

  private interface Call<T> {
    T call(int i) throws Exception;
  }

  private static List<Integer> race(int n, Call<Integer> call) throws Exception {
    List<Integer> out = new ArrayList<>();
    try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
      List<Future<Integer>> futures = new ArrayList<>();
      for (int i = 0; i < n; i++) {
        int index = i;
        futures.add(pool.submit(() -> call.call(index)));
      }
      for (Future<Integer> f : futures) {
        out.add(f.get());
      }
    }
    return out;
  }

  private static List<Response> raceResponses(int n, Call<Response> call) throws Exception {
    List<Response> out = new ArrayList<>();
    try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
      List<Future<Response>> futures = new ArrayList<>();
      for (int i = 0; i < n; i++) {
        int index = i;
        futures.add(pool.submit(() -> call.call(index)));
      }
      for (Future<Response> f : futures) {
        out.add(f.get());
      }
    }
    return out;
  }

  /** A client following 04 §2: on 423 it retries the identical request. */
  private int retryingWhileLocked(Map<String, Object> body) throws InterruptedException {
    while (true) {
      Response r = post(body);
      if (r.statusCode() != 423) {
        return r.statusCode();
      }
      assertThat(r.header("Retry-After")).isEqualTo("1");
      Thread.sleep(20);
    }
  }

  private Response post(Map<String, Object> body) {
    return as().body(body).post("/transactions");
  }

  private static Map<String, Object> transfer(
      String source, String destination, double amount, boolean overdraft) {
    Map<String, Object> body = new HashMap<>();
    body.put("amount", amount);
    body.put("precision", 100);
    body.put("reference", "ref_" + UUID.randomUUID());
    body.put("description", "race");
    body.put("currency", "USD");
    body.put("source", source);
    body.put("destination", destination);
    body.put("allow_overdraft", overdraft);
    body.put("skip_queue", true);
    return body;
  }

  private String balance() {
    return as().body(Map.of("ledger_id", ledger, "currency", "USD"))
        .post("/balances")
        .then()
        .statusCode(201)
        .extract()
        .path("balance_id");
  }

  private BigInteger balanceOf(String id) {
    return new BigInteger(
        as().get("/balances/" + id)
            .then()
            .statusCode(200)
            .extract()
            .jsonPath()
            .getString("balance"));
  }

  private long versionOf(String id) {
    return as().get("/balances/" + id)
        .then()
        .statusCode(200)
        .extract()
        .jsonPath()
        .getLong("version");
  }

  /** The sum of APPLIED rows into {@code balanceId}, read straight from the table. */
  private static BigInteger appliedInto(String balanceId) throws SQLException {
    try (Connection c = LedgerContainers.superuserConnection();
        PreparedStatement ps =
            c.prepareStatement(
                "SELECT COALESCE(SUM(precise_amount), 0)::text FROM ledger.transactions"
                    + " WHERE destination = ? AND status = 'APPLIED'")) {
      ps.setString(1, balanceId);
      try (ResultSet rs = ps.executeQuery()) {
        rs.next();
        return new BigInteger(rs.getString(1));
      }
    }
  }

  private RequestSpecification as() {
    return given().port(port).header("X-Jblink-Key", master).contentType(ContentType.JSON);
  }
}
