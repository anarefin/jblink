package com.jblink.ledger;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.startsWith;

import io.restassured.http.ContentType;
import io.restassured.response.ValidatableResponse;
import io.restassured.specification.RequestSpecification;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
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
 * {@code POST /refund-transaction/{id}} over HTTP against PostgreSQL and Redis, no worker running
 * (03 §8, 05 §5, 07 §5). Ports Jblink {@code api/transaction_dryrun_api_test.go
 * TestRefundWithoutBodyStillWorks} and {@code api/transaction_refund_idempotence_test.go} ({@code
 * TestRefundTwiceDoesNotReverseTheRefund}, {@code TestRefundStillRefundsSplitLegs}). Amounts are at
 * precision 100.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "ledger.security.platform-admin-key=" + RefundsIT.PLATFORM_KEY,
      "ledger.tenancy.master-key-bcrypt-cost=4"
    })
@Import(com.jblink.ledger.testsupport.LedgerContainersConfiguration.class)
class RefundsIT {

  static final String PLATFORM_KEY = "platform-it-key-refunds-0123456789ab";

  @LocalServerPort int port;

  String master;
  String ledger;
  String src;
  String dst;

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
    src = balance();
    dst = balance();
  }

  // TestRefundWithoutBodyStillWorks: no body queues the refund.
  @Test
  void aRefundWithoutABodyIsQueued() throws Exception {
    String id = pay(src, dst);

    // A raw client: no body and no Content-Type at all.
    HttpResponse<String> raw =
        HttpClient.newHttpClient()
            .send(
                HttpRequest.newBuilder(
                        URI.create("http://localhost:" + port + "/refund-transaction/" + id))
                    .header("X-Jblink-Key", master)
                    .POST(HttpRequest.BodyPublishers.noBody())
                    .build(),
                HttpResponse.BodyHandlers.ofString());
    assertThat(raw.statusCode()).as(raw.body()).isEqualTo(201);
    assertThat(raw.body()).contains("\"status\":\"QUEUED\"");
    // A JSON client with an empty body.
    String second = pay(src, dst);
    as().post("/refund-transaction/" + second)
        .then()
        .statusCode(201)
        .body("status", equalTo("QUEUED"))
        .body("reference", equalTo(second + "_refund"))
        .body("parent_transaction", equalTo(second))
        .body("source", equalTo(dst))
        .body("destination", equalTo(src));
    assertBalances(-20_000, 20_000);
  }

  // TestRefundTwiceDoesNotReverseTheRefund.
  @Test
  void aSyncRefundMovesTheMoneyBackOnceAndASecondIs409() {
    String id = pay(src, dst);

    refund(id, Map.of("skip_queue", true, "description", "goodwill", "meta_data", Map.of("k", "v")))
        .statusCode(201)
        .body("transaction_id", startsWith("txn_"))
        .body("status", equalTo("APPLIED"))
        .body("allow_overdraft", equalTo(true))
        .body("description", equalTo("goodwill"))
        .body("meta_data.k", equalTo("v"))
        .body("precise_amount", equalTo(10_000));
    assertBalances(0, 0);

    refund(id, Map.of("skip_queue", true))
        .statusCode(409)
        .body("error_detail.code", equalTo("TXN_ALREADY_REFUNDED"))
        .body("error", equalTo("transaction " + id + " has already been refunded"));
    assertBalances(0, 0);
  }

  @Test
  void unknownNonRefundableAndMalformedRequestsAreRefused() {
    refund("txn_" + UUID.randomUUID(), Map.of("skip_queue", true))
        .statusCode(404)
        .body("error_detail.code", equalTo("TXN_NOT_FOUND"));

    Map<String, Object> hold = body(src, dst);
    hold.put("inflight", true);
    String holdId =
        as().body(hold)
            .post("/transactions")
            .then()
            .statusCode(201)
            .extract()
            .path("transaction_id");
    refund(holdId, Map.of("skip_queue", true))
        .statusCode(400)
        .body("error_detail.code", equalTo("TXN_INVALID_STATUS_ACTION"));

    as().body("{not json").post("/refund-transaction/" + holdId).then().statusCode(400);
  }

  // Another tenant's transaction is unknown (07 §1, RLS).
  @Test
  void anotherTenantsTransactionIsNotFound() {
    String id = pay(src, dst);
    String other = TestTenants.create(port, PLATFORM_KEY).get("master_key");

    given()
        .port(port)
        .header("X-Jblink-Key", other)
        .contentType(ContentType.JSON)
        .body(Map.of("skip_queue", true))
        .post("/refund-transaction/" + id)
        .then()
        .statusCode(404)
        .body("error_detail.code", equalTo("TXN_NOT_FOUND"));
    assertBalances(-10_000, 10_000);
  }

  // 07 §5: refund-transaction maps to the transactions resource and needs :write.
  @Test
  void aReadOnlyKeyCannotRefund() {
    String id = pay(src, dst);
    String reader = apiKey(List.of("transactions:read"));
    String writer = apiKey(List.of("transactions:write"));

    withKey(reader)
        .body(Map.of("skip_queue", true))
        .post("/refund-transaction/" + id)
        .then()
        .statusCode(403);
    withKey(writer)
        .body(Map.of("skip_queue", true))
        .post("/refund-transaction/" + id)
        .then()
        .statusCode(201);
    assertBalances(0, 0);
  }

  // TestRefundTransaction_ConcurrentSingleWinner over HTTP, with the Redisson refund lock.
  @Test
  void concurrentRefundsOverHttpApplyOnce() throws Exception {
    String id = pay(src, dst);
    List<Future<Integer>> calls = new ArrayList<>();
    try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
      for (int i = 0; i < 8; i++) {
        calls.add(
            pool.submit(() ->
                as().body(Map.of("skip_queue", true))
                    .post("/refund-transaction/" + id)
                    .statusCode()));
      }
    }
    List<Integer> statuses = new ArrayList<>();
    for (Future<Integer> f : calls) {
      statuses.add(f.get());
    }
    assertThat(statuses).filteredOn(s -> s == 201).hasSize(1);
    assertThat(statuses).filteredOn(s -> s == 409).hasSize(7);
    assertBalances(0, 0);
  }

  // 10 §4 "refund of a split" (TestRefundStillRefundsSplitLegs): every leg moves back.
  @Test
  void refundingASplitParentRefundsEveryLeg() {
    String a = balance();
    String b = balance();
    Map<String, Object> split = body(src, "");
    split.remove("destination");
    split.put(
        "destinations",
        List.of(
            Map.of("identifier", a, "distribution", "50%"),
            Map.of("identifier", b, "distribution", "left")));
    String parent =
        as().body(split)
            .post("/transactions")
            .then()
            .statusCode(201)
            .extract()
            .path("transaction_id");

    refund(parent, Map.of("skip_queue", true)).statusCode(201).body("status", equalTo("APPLIED"));

    balanceOf(src).body("balance", equalTo(0));
    balanceOf(a).body("balance", equalTo(0));
    balanceOf(b).body("balance", equalTo(0));
    refund(parent, Map.of("skip_queue", true))
        .statusCode(409)
        .body("error_detail.code", equalTo("TXN_ALREADY_REFUNDED"));
  }

  private ValidatableResponse refund(String id, Map<String, Object> body) {
    return as().body(body).post("/refund-transaction/" + id).then();
  }

  private String pay(String from, String to) {
    return as().body(body(from, to))
        .post("/transactions")
        .then()
        .statusCode(201)
        .body("status", equalTo("APPLIED"))
        .extract()
        .path("transaction_id");
  }

  private static Map<String, Object> body(String from, String to) {
    Map<String, Object> body = new HashMap<>();
    body.put("amount", 100);
    body.put("precision", 100);
    body.put("currency", "USD");
    body.put("reference", "pay_" + UUID.randomUUID());
    body.put("description", "payment");
    body.put("source", from);
    body.put("destination", to);
    body.put("allow_overdraft", true);
    body.put("skip_queue", true);
    return body;
  }

  private String apiKey(List<String> scopes) {
    Map<String, Object> body = new HashMap<>();
    body.put("name", "refunds");
    body.put("scopes", scopes);
    body.put("owner", "owner_" + UUID.randomUUID());
    body.put("expires_at", "2099-01-01T00:00:00Z");
    return as().body(body).post("/api-keys").then().statusCode(201).extract().path("key");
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

  private RequestSpecification withKey(String key) {
    return given().port(port).header("X-Jblink-Key", key).contentType(ContentType.JSON);
  }

  private RequestSpecification as() {
    return withKey(master);
  }
}
