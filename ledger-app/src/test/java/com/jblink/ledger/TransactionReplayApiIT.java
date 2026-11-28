package com.jblink.ledger;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.nullValue;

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
 * Idempotent replay over HTTP (03 §3.1, TE-2a/b/c, D-13, 06 §3): a timed-out client resends and
 * gets the original row with {@code Idempotent-Replayed: true}; a different body under the same
 * reference is 409 {@code TXN_IDEMPOTENCY_MISMATCH}; N concurrent identical requests write one row.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "ledger.security.platform-admin-key=" + TransactionReplayApiIT.PLATFORM_KEY,
      "ledger.tenancy.master-key-bcrypt-cost=4"
    })
@Import(com.jblink.ledger.testsupport.LedgerContainersConfiguration.class)
class TransactionReplayApiIT {

  static final String PLATFORM_KEY = "platform-it-key-replay-api-012345";
  static final String REPLAYED = "Idempotent-Replayed";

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

  // TE-2a: 200, the stored row rendered like the 201, the header, and no second effect.
  @Test
  void aResendWithTheSameBodyIs200WithTheStoredRow() {
    String dst = balance();
    Map<String, Object> body = transfer("@World", dst, "ref_" + UUID.randomUUID());
    body.put("meta_data", Map.of("order", "o-1"));

    Response created = post(body);
    assertThat(created.statusCode()).isEqualTo(201);
    assertThat(created.header(REPLAYED)).isNull();

    body.put("description", "resent");
    body.put("meta_data", Map.of("order", "o-2"));
    Response replayed = post(body);

    assertThat(replayed.statusCode()).isEqualTo(200);
    assertThat(replayed.header(REPLAYED)).isEqualTo("true");
    assertThat(replayed.jsonPath().getMap("$"))
        .isEqualTo(created.jsonPath().getMap("$"))
        .containsEntry("description", "payout")
        .containsEntry("skip_queue", true);
    assertThat(balanceOf(dst)).isEqualTo(BigInteger.valueOf(150));
    assertThat(rowsWith(body.get("reference"))).isEqualTo(1);
  }

  // TE-2b, 06 §3: error_detail.details names the stored row.
  @Test
  void aDifferentBodyWithTheSameReferenceIs409IdempotencyMismatch() {
    String dst = balance();
    String reference = "ref_" + UUID.randomUUID();
    Map<String, Object> body = transfer("@World", dst, reference);
    String id = post(body).then().statusCode(201).extract().path("transaction_id");

    body.put("amount", 2);
    as().body(body)
        .post("/transactions")
        .then()
        .statusCode(409)
        .header(REPLAYED, nullValue())
        .body("error_detail.code", equalTo("TXN_IDEMPOTENCY_MISMATCH"))
        .body("error_detail.details.transaction_id", equalTo(id))
        .body("error_detail.details.reference", equalTo(reference));
    assertThat(balanceOf(dst)).isEqualTo(BigInteger.valueOf(150));
  }

  // 03 §3.1, 11 §5: a refused request persists nothing, so the retry runs normally.
  @Test
  void aRetryAfterInsufficientFundsRunsAgain() {
    String src = balance();
    String dst = balance();
    Map<String, Object> body = transfer(src, dst, "ref_" + UUID.randomUUID());
    body.put("allow_overdraft", false);
    post(body).then().statusCode(400).body("error_detail.code", equalTo("TXN_INSUFFICIENT_FUNDS"));
    post(transfer("@World", src, "ref_" + UUID.randomUUID())).then().statusCode(201);

    Response retried = post(body);
    assertThat(retried.statusCode()).isEqualTo(201);
    assertThat(retried.header(REPLAYED)).isNull();
  }

  // TE-2c, 10 §4: N identical concurrent requests, one row and one balance effect.
  @Test
  @Timeout(value = 2, unit = TimeUnit.MINUTES)
  void concurrentIdenticalRequestsProduceExactlyOneTransaction() throws Exception {
    String dst = balance();
    String reference = "ref_" + UUID.randomUUID();
    Map<String, Object> body = transfer("@World", dst, reference);
    int n = 20;

    List<Response> responses = new ArrayList<>();
    try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
      List<Future<Response>> futures = new ArrayList<>();
      for (int i = 0; i < n; i++) {
        futures.add(pool.submit(() -> retryingWhileLocked(body)));
      }
      for (Future<Response> f : futures) {
        responses.add(f.get());
      }
    }

    assertThat(responses.stream().filter(r -> r.statusCode() == 201)).hasSize(1);
    assertThat(responses.stream().filter(r -> r.statusCode() == 200))
        .hasSize(n - 1)
        .allSatisfy(r -> assertThat(r.header(REPLAYED)).isEqualTo("true"));
    assertThat(responses.stream().map(r -> r.jsonPath().getString("transaction_id")).distinct())
        .hasSize(1);
    assertThat(rowsWith(reference)).isEqualTo(1);
    assertThat(balanceOf(dst)).isEqualTo(BigInteger.valueOf(150));

    Map<String, Object> different = new HashMap<>(body);
    different.put("destination", balance());
    post(different)
        .then()
        .statusCode(409)
        .body("error_detail.code", equalTo("TXN_IDEMPOTENCY_MISMATCH"));
  }

  /** A client following 04 §2: on 423 it retries the identical request. */
  private Response retryingWhileLocked(Map<String, Object> body) throws InterruptedException {
    while (true) {
      Response r = post(body);
      if (r.statusCode() != 423) {
        return r;
      }
      Thread.sleep(20);
    }
  }

  private Response post(Map<String, Object> body) {
    return as().body(body).post("/transactions");
  }

  private static Map<String, Object> transfer(String source, String destination, String ref) {
    Map<String, Object> body = new HashMap<>();
    body.put("amount", 1.5);
    body.put("precision", 100);
    body.put("reference", ref);
    body.put("description", "payout");
    body.put("currency", "USD");
    body.put("source", source);
    body.put("destination", destination);
    body.put("allow_overdraft", true);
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

  private static long rowsWith(Object reference) {
    try (Connection c = LedgerContainers.superuserConnection();
        PreparedStatement ps =
            c.prepareStatement("SELECT count(*) FROM ledger.transactions WHERE reference = ?")) {
      ps.setString(1, (String) reference);
      try (ResultSet rs = ps.executeQuery()) {
        rs.next();
        return rs.getLong(1);
      }
    } catch (SQLException e) {
      throw new IllegalStateException(e);
    }
  }

  private RequestSpecification as() {
    return given().port(port).header("X-Jblink-Key", master).contentType(ContentType.JSON);
  }
}
