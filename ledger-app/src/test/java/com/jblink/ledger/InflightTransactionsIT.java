package com.jblink.ledger;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.not;

import io.restassured.http.ContentType;
import io.restassured.response.Response;
import io.restassured.response.ValidatableResponse;
import io.restassured.specification.RequestSpecification;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;

/**
 * {@code PUT /transactions/inflight/{txID}} over HTTP against PostgreSQL and Redis, no worker
 * running (03 §7, 05 §5). Ports Jblink {@code api/inflight_reference_test.go} (all seven), {@code
 * api/inflight_queue_test.go} ({@code TestInflightCommit_QueuedByDefault}, {@code
 * _QueuedMultiSourceParent}, {@code _QueuedMultiDestinationParent}) and {@code
 * api/transaction_api_test.go TestInflightCommitRejectsNonPositivePreciseAmount}. Every hold is
 * 100.00 at precision 100 (precise 10000).
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "ledger.security.platform-admin-key=" + InflightTransactionsIT.PLATFORM_KEY,
      "ledger.tenancy.master-key-bcrypt-cost=4"
    })
@Import(com.jblink.ledger.testsupport.LedgerContainersConfiguration.class)
class InflightTransactionsIT {

  static final String PLATFORM_KEY = "platform-it-key-inflight-0123456789";

  @LocalServerPort int port;

  String master;
  String ledger;
  String src;
  String dst;
  String holdId;

  @BeforeEach
  void hold() {
    master = TestTenants.create(port, PLATFORM_KEY).get("master_key");
    ledger =
        as().body(Map.of("name", "ops"))
            .post("/ledgers")
            .then()
            .statusCode(201)
            .extract()
            .path("ledger_id");
    src = balance();
    dst = balance();
    holdId = createHold(src, dst);
  }

  // TestInflightCommitReference_RepeatIsReplayed.
  @Test
  void aRepeatedCommitReferenceIsReplayed() {
    String ref = "capture_" + UUID.randomUUID();
    Response first = update(commit(3000, ref, true)).then().statusCode(200).extract().response();
    Response second = update(commit(3000, ref, true)).then().statusCode(200).extract().response();

    assertThat(second.<String>path("transaction_id"))
        .isEqualTo(first.<String>path("transaction_id"));
    assertThat(first.<String>path("status")).isEqualTo("APPLIED");
    assertThat(first.<String>path("parent_transaction")).isEqualTo(holdId);
    assertThat(first.<String>path("reference")).isEqualTo(ref);
    assertBalances(-3000, 3000);
  }

  // TestInflightCommitReference_ReuseWithDifferentAmountConflicts.
  @Test
  void aReusedReferenceWithAnotherAmountIs409() {
    String ref = "capture_" + UUID.randomUUID();
    update(commit(3000, ref, true)).then().statusCode(200);
    update(commit(2000, ref, true))
        .then()
        .statusCode(409)
        .body("error_detail.code", equalTo("TXN_DUPLICATE_REFERENCE"));
    assertBalances(-3000, 3000);
  }

  // TestInflightCommitReference_DistinctReferencesBothApply.
  @Test
  void distinctReferencesBothApply() {
    String a =
        update(commit(3000, "capture_" + UUID.randomUUID(), true))
            .then()
            .statusCode(200)
            .extract()
            .path("transaction_id");
    String b =
        update(commit(2000, "capture_" + UUID.randomUUID(), true))
            .then()
            .statusCode(200)
            .extract()
            .path("transaction_id");
    assertThat(a).isNotEqualTo(b);
    assertBalances(-5000, 5000);
  }

  // TestInflightCommitReference_QueuedRepeatAnsweredSynchronously.
  @Test
  void aQueuedRepeatOfASettledReferenceIsAnsweredSynchronously() {
    String ref = "capture_" + UUID.randomUUID();
    String first =
        update(commit(3000, ref, true)).then().statusCode(200).extract().path("transaction_id");

    update(commit(3000, ref, false))
        .then()
        .statusCode(200)
        .body("transaction_id", equalTo(first))
        .body("queued", not(equalTo(true)));
    // Nothing was enqueued for the repeat, so a new queued capture is accepted rather than 409.
    update(commit(1000, "capture_" + UUID.randomUUID(), false))
        .then()
        .statusCode(200)
        .body("queued", equalTo(true));
  }

  // TestInflightCommitReference_QueuedReuseWithDifferentAmountConflicts.
  @Test
  void aQueuedReuseWithAnotherAmountIs409() {
    String ref = "capture_" + UUID.randomUUID();
    update(commit(3000, ref, true)).then().statusCode(200);
    update(commit(2000, ref, false))
        .then()
        .statusCode(409)
        .body("error_detail.code", equalTo("TXN_DUPLICATE_REFERENCE"));
  }

  // TestInflightCommitReference_ConcurrentRepeatAppliesOnce: callers retry while another request
  // holds the hold's lock (423), so every attempt gets a real answer.
  @Test
  void concurrentRepeatsApplyOnce() throws Exception {
    String ref = "capture_" + UUID.randomUUID();
    List<Future<Response>> calls = new java.util.ArrayList<>();
    try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
      for (int i = 0; i < 8; i++) {
        calls.add(
            pool.submit(() -> {
              Response r = null;
              for (int attempt = 0; attempt < 100; attempt++) {
                r = update(commit(3000, ref, true));
                if (r.statusCode() != 423) {
                  return r;
                }
                Thread.sleep(20);
              }
              return r;
            }));
      }
      Set<String> ids = new HashSet<>();
      for (Future<Response> f : calls) {
        Response r = f.get();
        assertThat(r.statusCode()).isEqualTo(200);
        ids.add(r.path("transaction_id"));
      }
      assertThat(ids).hasSize(1);
    }
    assertBalances(-3000, 3000);
  }

  // TestInflightVoidReference_RepeatIsReplayed.
  @Test
  void aRepeatedVoidReferenceIsReplayed() {
    Map<String, Object> body =
        Map.of("status", "void", "reference", "void_" + UUID.randomUUID(), "skip_queue", true);
    String first = update(body).then().statusCode(200).extract().path("transaction_id");
    update(body).then().statusCode(200).body("transaction_id", equalTo(first));
    assertBalances(0, 0);
  }

  // TestInflightCommit_QueuedByDefault: 200 with the still-INFLIGHT hold and queued:true; the row
  // stays INFLIGHT with no worker; a second action while the first is queued is 409.
  @Test
  void aCommitIsQueuedByDefault() {
    update(Map.of("status", "commit"))
        .then()
        .statusCode(200)
        .body("queued", equalTo(true))
        .body("status", equalTo("INFLIGHT"))
        .body("transaction_id", equalTo(holdId));
    as().get("/transactions/" + holdId).then().body("status", equalTo("INFLIGHT"));
    update(Map.of("status", "commit"))
        .then()
        .statusCode(409)
        .body("error_detail.code", equalTo("GEN_CONFLICT"));
    assertBalances(0, 0);
  }

  // TestInflightCommit_QueuedMultiSourceParent / _QueuedMultiDestinationParent: the parent id of
  // a sync inflight split is accepted on the queued path.
  @Test
  void aQueuedCommitOfASplitParentIsAccepted() {
    for (boolean onSources : new boolean[] {true, false}) {
      String a = balance();
      String b = balance();
      String single = balance();
      Map<String, Object> body = new HashMap<>();
      body.put("amount", 20);
      body.put("precision", 100);
      body.put("currency", "USD");
      body.put("reference", "split_" + UUID.randomUUID());
      body.put("description", "split hold");
      body.put("allow_overdraft", true);
      body.put("inflight", true);
      body.put("skip_queue", true);
      List<Map<String, String>> sides =
          List.of(
              Map.of("identifier", a, "distribution", "50%"),
              Map.of("identifier", b, "distribution", "left"));
      body.put(onSources ? "sources" : "destinations", sides);
      body.put(onSources ? "destination" : "source", single);
      String parent =
          as().body(body)
              .post("/transactions")
              .then()
              .statusCode(201)
              .body("status", equalTo("INFLIGHT"))
              .extract()
              .path("transaction_id");

      given()
          .port(port)
          .header("X-Jblink-Key", master)
          .contentType(ContentType.JSON)
          .body(Map.of("status", "commit"))
          .put("/transactions/inflight/" + parent)
          .then()
          .statusCode(200)
          .body("queued", equalTo(true));
    }
  }

  // TestInflightCommitRejectsNonPositivePreciseAmount.
  @Test
  void aNonPositivePreciseAmountIsRefused() {
    for (Map<String, Object> body :
        List.<Map<String, Object>>of(
            Map.of("status", "commit", "precise_amount", -100),
            Map.of("status", "commit", "precise_amount", 0),
            Map.of("status", "void", "precise_amount", -100))) {
      given()
          .port(port)
          .header("X-Jblink-Key", master)
          .contentType(ContentType.JSON)
          .body(body)
          .put("/transactions/inflight/txn_" + UUID.randomUUID())
          .then()
          .statusCode(400)
          .body("error_detail.code", equalTo("TXN_INVALID_AMOUNT"))
          .body("error", equalTo("precise_amount must be positive"));
    }
  }

  // IF-6, IF-2 and the Money bounds over HTTP.
  @Test
  void badStatusesAmountsAndTargetsAreRefused() {
    update(Map.of("status", "capture"))
        .then()
        .statusCode(400)
        .body("error_detail.code", equalTo("TXN_INVALID_STATUS_ACTION"));
    as().body("{\"status\":\"commit\",\"precise_amount\":1e999999999}")
        .put("/transactions/inflight/" + holdId)
        .then()
        .statusCode(400)
        .body("error_detail.code", equalTo("TXN_INVALID_AMOUNT"));
    update(Map.of("status", "commit", "amount", -1, "skip_queue", true))
        .then()
        .statusCode(400)
        .body("error_detail.code", equalTo("TXN_INVALID_AMOUNT"));
    update(Map.of("status", "commit", "precise_amount", 10_001, "skip_queue", true))
        .then()
        .statusCode(400)
        .body("error_detail.code", equalTo("TXN_COMMIT_AMOUNT_EXCEEDED"));
    as().body(Map.of("status", "commit", "skip_queue", true))
        .put("/transactions/inflight/txn_" + UUID.randomUUID())
        .then()
        .statusCode(404)
        .body("error_detail.code", equalTo("TXN_NOT_FOUND"));
    // A full commit then a void: the void finds nothing left.
    update(Map.of("status", "commit", "amount", 100, "skip_queue", true))
        .then()
        .statusCode(200)
        .body("amount", equalTo(100));
    update(Map.of("status", "void", "skip_queue", true))
        .then()
        .statusCode(409)
        .body("error_detail.code", equalTo("TXN_ALREADY_COMMITTED"));
    assertBalances(-10_000, 10_000);
  }

  private Response update(Map<String, Object> body) {
    return as().body(body).put("/transactions/inflight/" + holdId);
  }

  private static Map<String, Object> commit(long precise, String reference, boolean skipQueue) {
    return Map.of(
        "status",
        "commit",
        "precise_amount",
        precise,
        "reference",
        reference,
        "skip_queue",
        skipQueue);
  }

  private String createHold(String source, String destination) {
    Map<String, Object> body = new HashMap<>();
    body.put("amount", 100);
    body.put("precision", 100);
    body.put("currency", "USD");
    body.put("reference", "hold_" + UUID.randomUUID());
    body.put("description", "hold");
    body.put("source", source);
    body.put("destination", destination);
    body.put("allow_overdraft", true);
    body.put("inflight", true);
    body.put("skip_queue", true);
    return as().body(body)
        .post("/transactions")
        .then()
        .statusCode(201)
        .body("status", equalTo("INFLIGHT"))
        .extract()
        .path("transaction_id");
  }

  private void assertBalances(long source, long destination) {
    balanceOf(src).body("balance", equalTo((int) source));
    balanceOf(dst).body("balance", equalTo((int) destination));
  }

  private ValidatableResponse balanceOf(String id) {
    return as().get("/balances/" + id).then().statusCode(200);
  }

  private String balance() {
    return as().body(Map.of("ledger_id", ledger, "currency", "USD"))
        .post("/balances")
        .then()
        .statusCode(201)
        .extract()
        .path("balance_id");
  }

  private RequestSpecification as() {
    return given().port(port).header("X-Jblink-Key", master).contentType(ContentType.JSON);
  }
}
