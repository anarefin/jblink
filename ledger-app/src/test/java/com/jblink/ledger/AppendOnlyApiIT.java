package com.jblink.ledger;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;
import static org.hamcrest.Matchers.startsWith;

import io.restassured.http.ContentType;
import io.restassured.response.ValidatableResponse;
import io.restassured.specification.RequestSpecification;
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
 * Jledger ticket 06 over HTTP: linked reversals ({@code POST /transactions/{id}/reverse}, D-106)
 * and the metadata history ({@code GET /{ledgers|balances|transactions}/{id}/metadata/history},
 * D-106b). Amounts are at precision 100.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "ledger.security.platform-admin-key=" + AppendOnlyApiIT.PLATFORM_KEY,
      "ledger.tenancy.master-key-bcrypt-cost=4"
    })
@Import(com.jblink.ledger.testsupport.LedgerContainersConfiguration.class)
class AppendOnlyApiIT {

  static final String PLATFORM_KEY = "platform-it-key-append-only-0123456";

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

  @Test
  void aReversalPostsTheLinkedOppositeTransaction() {
    String id = pay(src, dst);

    reverse(id)
        .statusCode(201)
        .body("transaction_id", startsWith("txn_"))
        .body("status", equalTo("APPLIED"))
        .body("parent_transaction", equalTo(id))
        .body("reference", equalTo(id + "_reversal"))
        .body("source", equalTo(dst))
        .body("destination", equalTo(src))
        .body("precise_amount", equalTo(10_000))
        .body("currency", equalTo("USD"))
        .body("meta_data.reversal_of", equalTo(id));
    balanceOf(src).body("balance", equalTo(0));
    balanceOf(dst).body("balance", equalTo(0));
  }

  @Test
  void aSecondReversalAReversalOfAReversalAndOtherTargetsAreRefused() {
    String id = pay(src, dst);
    String reversal = reverse(id).statusCode(201).extract().path("transaction_id");

    reverse(id).statusCode(409).body("error_detail.code", equalTo("TXN_ALREADY_REVERSED"));
    reverse(reversal)
        .statusCode(400)
        .body("error_detail.code", equalTo("TXN_INVALID_STATUS_ACTION"));
    reverse("txn_" + UUID.randomUUID())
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
    reverse(holdId).statusCode(400).body("error_detail.code", equalTo("TXN_INVALID_STATUS_ACTION"));

    // A refunded transaction counts as corrected: no reversal on top.
    String refunded = pay(src, dst);
    as().body(Map.of("skip_queue", true))
        .post("/refund-transaction/" + refunded)
        .then()
        .statusCode(201);
    reverse(refunded).statusCode(409).body("error_detail.code", equalTo("TXN_ALREADY_REVERSED"));
  }

  @Test
  void concurrentReversalsYieldExactlyOne() throws Exception {
    String id = pay(src, dst);
    List<Future<Integer>> calls = new ArrayList<>();
    try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
      for (int i = 0; i < 8; i++) {
        calls.add(pool.submit(() -> as().post("/transactions/" + id + "/reverse").statusCode()));
      }
    }
    List<Integer> statuses = new ArrayList<>();
    for (Future<Integer> f : calls) {
      statuses.add(f.get());
    }
    assertThat(statuses).filteredOn(s -> s == 201).hasSize(1);
    assertThat(statuses).filteredOn(s -> s != 201).allMatch(s -> s == 409 || s == 423);
    balanceOf(src).body("balance", equalTo(0));
    balanceOf(dst).body("balance", equalTo(0));
  }

  @Test
  void aReadOnlyKeyCannotReverse() {
    String id = pay(src, dst);
    withKey(apiKey(List.of("transactions:read")))
        .post("/transactions/" + id + "/reverse")
        .then()
        .statusCode(403);
  }

  @Test
  void metadataHistoryListsEveryChangeOldestFirstWithPagination() {
    as().body(Map.of("meta_data", Map.of("a", 1)))
        .post("/" + ledger + "/metadata")
        .then()
        .statusCode(200);
    as().body(Map.of("meta_data", Map.of("a", 2)))
        .post("/" + ledger + "/metadata")
        .then()
        .statusCode(200);
    as().body(Map.of("meta_data", Map.of("b", true)))
        .post("/" + ledger + "/metadata")
        .then()
        .statusCode(200);

    as().get("/ledgers/" + ledger + "/metadata/history")
        .then()
        .statusCode(200)
        .body("$", hasSize(3))
        .body("entity_type", contains("ledger", "ledger", "ledger"))
        .body("entity_id[0]", equalTo(ledger))
        .body("changed_by[0]", equalTo("master_key"))
        .body("changed_at[0]", notNullValue())
        .body("old_value[0]", equalTo(Map.of()))
        .body("new_value[0].a", equalTo(1))
        .body("old_value[1].a", equalTo(1))
        .body("new_value[1].a", equalTo(2))
        .body("new_value[2].b", equalTo(true));
    as().get("/ledgers/" + ledger + "/metadata/history?limit=1&offset=1")
        .then()
        .statusCode(200)
        .body("$", hasSize(1))
        .body("new_value[0].a", equalTo(2))
        .body("new_value[0].b", nullValue());
    as().get("/ledgers/" + ledger + "/metadata/history?limit=101").then().statusCode(400);

    as().body(Map.of("meta_data", Map.of("x", "y")))
        .post("/" + src + "/metadata")
        .then()
        .statusCode(200);
    as().get("/balances/" + src + "/metadata/history")
        .then()
        .statusCode(200)
        .body("entity_type", contains("balance"))
        .body("new_value[0].x", equalTo("y"));

    String id = pay(src, dst);
    as().body(Map.of("meta_data", Map.of("note", "n")))
        .post("/" + id + "/metadata")
        .then()
        .statusCode(200);
    String reader = apiKey(List.of("transactions:read"));
    withKey(reader)
        .get("/transactions/" + id + "/metadata/history")
        .then()
        .statusCode(200)
        .body("entity_type", contains("transaction"))
        .body("new_value[0].note", equalTo("n"));
    withKey(reader).get("/ledgers/" + ledger + "/metadata/history").then().statusCode(403);
  }

  @Test
  void metadataHistoryIsTenantIsolatedAndUnknownEntitiesAre404() {
    as().body(Map.of("meta_data", Map.of("a", 1)))
        .post("/" + ledger + "/metadata")
        .then()
        .statusCode(200);
    String other = TestTenants.create(port, PLATFORM_KEY).get("master_key");

    withKey(other)
        .get("/ledgers/" + ledger + "/metadata/history")
        .then()
        .statusCode(404)
        .body("error_detail.code", equalTo("LGR_NOT_FOUND"));
    as().get("/balances/bln_" + UUID.randomUUID() + "/metadata/history")
        .then()
        .statusCode(404)
        .body("error_detail.code", equalTo("BAL_NOT_FOUND"));
    as().get("/transactions/txn_" + UUID.randomUUID() + "/metadata/history")
        .then()
        .statusCode(404)
        .body("error_detail.code", equalTo("TXN_NOT_FOUND"));
    // A known entity with no changes yet has an empty history.
    as().get("/balances/" + dst + "/metadata/history").then().statusCode(200).body("$", hasSize(0));
  }

  private ValidatableResponse reverse(String id) {
    return as().post("/transactions/" + id + "/reverse").then();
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
    body.put("name", "append-only");
    body.put("scopes", scopes);
    body.put("owner", "owner_" + UUID.randomUUID());
    body.put("expires_at", "2099-01-01T00:00:00Z");
    return as().body(body).post("/api-keys").then().statusCode(201).extract().path("key");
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
