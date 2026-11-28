package com.jblink.ledger;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasKey;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;

import io.restassured.http.ContentType;
import io.restassured.response.ValidatableResponse;
import io.restassured.specification.RequestSpecification;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;

/**
 * {@code POST /transactions/inflight/bulk/{commit|void}} (03 §7 IF-12, BK-7) and {@code PUT
 * /transactions/inflight/{bulk_id}} (IF-10) over HTTP against PostgreSQL and Redis, no worker
 * running. Ports Jblink {@code api/transaction_bulk_inflight_test.go} (all five) and {@code
 * api/inflight_queue_test.go TestInflightCommit_QueuedBulkBatchParent}. Every hold is 100.00 at
 * precision 100 (precise 10000).
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "ledger.security.platform-admin-key=" + BulkInflightTransactionsIT.PLATFORM_KEY,
      "ledger.tenancy.master-key-bcrypt-cost=4"
    })
@Import(com.jblink.ledger.testsupport.LedgerContainersConfiguration.class)
class BulkInflightTransactionsIT {

  static final String PLATFORM_KEY = "platform-it-key-bulk-inflight-0123456789";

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

  // IF-12 over HTTP: 200 with one result per item, in order; failures carry a code and message,
  // successes neither.
  @Test
  void aMixedCommitBatchAnswers200WithEveryItemsResult() {
    String full = hold();
    String partial = hold();
    String voided = hold();
    as().body(Map.of("status", "void", "skip_queue", true))
        .put("/transactions/inflight/" + voided)
        .then()
        .statusCode(200);
    String unknown = "txn_" + UUID.randomUUID();
    String over = hold();

    ValidatableResponse r =
        as().body(
                Map.of(
                    "skip_queue",
                    true,
                    "transactions",
                    List.of(
                        Map.of("transaction_id", full),
                        Map.of("transaction_id", partial, "amount", 30),
                        Map.of("transaction_id", voided),
                        Map.of("transaction_id", unknown),
                        Map.of("transaction_id", over, "precise_amount", 10_001))))
            .post("/transactions/inflight/bulk/commit")
            .then()
            .statusCode(200)
            .body("succeeded", equalTo(2))
            .body("failed", equalTo(3))
            .body("results.transaction_id", equalTo(List.of(full, partial, voided, unknown, over)))
            .body(
                "results.status",
                equalTo(List.of("succeeded", "succeeded", "failed", "failed", "failed")))
            .body("results[0]", not(hasKey("code")))
            .body("results[0]", not(hasKey("message")))
            .body("results[2].code", equalTo("ALREADY_VOIDED"))
            .body("results[2].message", equalTo("transaction has already been voided"))
            .body("results[3].code", equalTo("NOT_FOUND"))
            .body("results[4].code", equalTo("INVALID_AMOUNT"));
    r.body("results[1].code", nullValue());
    // 100.00 + 30.00 committed.
    balanceOf(src).body("balance", equalTo(-13_000));
    balanceOf(dst).body("balance", equalTo(13_000));
  }

  // IF-7, IF-12: queued by default; a hold with an action pending is ALREADY_QUEUED.
  @Test
  void aQueuedVoidBatchReportsQueuedAndAlreadyQueued() {
    String pending = hold();
    as().body(Map.of("status", "commit"))
        .put("/transactions/inflight/" + pending)
        .then()
        .statusCode(200)
        .body("queued", equalTo(true));
    String fresh = hold();

    as().body(Map.of("transaction_ids", List.of(fresh, pending)))
        .post("/transactions/inflight/bulk/void")
        .then()
        .statusCode(200)
        .body("succeeded", equalTo(2))
        .body("failed", equalTo(0))
        .body("results.status", equalTo(List.of("queued", "queued")))
        .body("results.code", equalTo(List.of("QUEUED", "ALREADY_QUEUED")))
        .body("results[0]", not(hasKey("message")));
    as().get("/transactions/" + fresh).then().body("status", equalTo("INFLIGHT"));
    balanceOf(src).body("balance", equalTo(0)).body("inflight_balance", equalTo(-20_000));
  }

  // TestBulkVoidInflight_RejectsEmptyList, _RejectsOversizedList, _RejectsMalformedJSON,
  // TestBulkCommitInflight_RejectsEmptyList, _RejectsOversizedList (BK-7).
  @Test
  void emptyOversizedAndMalformedRequestsAre400() {
    String h = hold();
    as().body(Map.of("transaction_ids", List.of()))
        .post("/transactions/inflight/bulk/void")
        .then()
        .statusCode(400)
        .body("error_detail.code", equalTo("TXN_BULK_EMPTY"))
        .body("error", containsString("cannot be empty"));
    List<String> ids = new ArrayList<>(List.of(h));
    List<Map<String, Object>> items = new ArrayList<>(List.of(Map.of("transaction_id", h)));
    for (int i = 0; i < 100; i++) {
      ids.add("txn_" + i);
      items.add(Map.of("transaction_id", "txn_" + i));
    }
    as().body(Map.of("transaction_ids", ids, "skip_queue", true))
        .post("/transactions/inflight/bulk/void")
        .then()
        .statusCode(400)
        .body("error_detail.code", equalTo("TXN_BULK_LIMIT_EXCEEDED"))
        .body("error", containsString("too many transaction_ids"));
    as().body("{\"transaction_ids\": \"not-an-array\"}")
        .post("/transactions/inflight/bulk/void")
        .then()
        .statusCode(400);
    as().body(Map.of("transactions", List.of()))
        .post("/transactions/inflight/bulk/commit")
        .then()
        .statusCode(400)
        .body("error", containsString("cannot be empty"));
    as().body(Map.of("transactions", items, "skip_queue", true))
        .post("/transactions/inflight/bulk/commit")
        .then()
        .statusCode(400)
        .body("error", containsString("too many transactions"));
    as().get("/transactions/" + h).then().body("status", equalTo("INFLIGHT"));
    balanceOf(src).body("balance", equalTo(0));
  }

  // Money bounds and the single-commit amount rules apply to each item; one bad item refuses the
  // whole request and nothing is acted on, dry run or not (ticket 25).
  @Test
  void aBadAmountRefusesTheWholeRequestDryRunOrNot() {
    String h = hold();
    as().body(
            "{\"skip_queue\":true,\"transactions\":[{\"transaction_id\":\""
                + h
                + "\"},{\"transaction_id\":\""
                + h
                + "\",\"precise_amount\":1e999999999}]}")
        .post("/transactions/inflight/bulk/commit")
        .then()
        .statusCode(400)
        .body("error_detail.code", equalTo("TXN_INVALID_AMOUNT"))
        .body("error", containsString("transactions[1]"));
    as().body(
            Map.of(
                "skip_queue",
                true,
                "transactions",
                List.of(Map.of("transaction_id", h, "amount", -1))))
        .post("/transactions/inflight/bulk/commit")
        .then()
        .statusCode(400)
        .body("error_detail.code", equalTo("TXN_INVALID_AMOUNT"));
    as().body(Map.of("skip_queue", true, "transactions", List.of(Map.of("amount", 1))))
        .post("/transactions/inflight/bulk/commit")
        .then()
        .statusCode(400)
        .body("error_detail.code", equalTo("TXN_VALIDATION_ERROR"));
    as().body(
            Map.of(
                "skip_queue",
                true,
                "dry_run",
                true,
                "transactions",
                List.of(Map.of("transaction_id", h, "amount", -1))))
        .post("/transactions/inflight/bulk/commit")
        .then()
        .statusCode(400)
        .body("error_detail.code", equalTo("TXN_INVALID_AMOUNT"));
    as().get("/transactions/" + h).then().body("status", equalTo("INFLIGHT"));
    balanceOf(src).body("balance", equalTo(0)).body("inflight_balance", equalTo(-10_000));
  }

  // TestInflightCommit_QueuedBulkBatchParent: a sync inflight bulk's batch id is accepted on the
  // queued path (queued:true).
  @Test
  void aQueuedCommitOfABulkBatchIdIsAccepted() {
    String batch = inflightBatch(true);

    as().body(Map.of("status", "commit"))
        .put("/transactions/inflight/" + batch)
        .then()
        .statusCode(200)
        .body("queued", equalTo(true))
        .body("transaction_id", equalTo(batch))
        .body("status", equalTo("INFLIGHT"));
  }

  // IF-10: skip_queue commit, then void, of a bulk batch id settle every leg of the batch.
  @Test
  void aBulkBatchIdIsCommittedAndThenHasNothingLeftToVoid() {
    String batch = inflightBatch(true);

    as().body(Map.of("status", "commit", "skip_queue", true))
        .put("/transactions/inflight/" + batch)
        .then()
        .statusCode(200)
        .body("status", equalTo("APPLIED"));
    balanceOf(src).body("balance", equalTo(-1500)).body("inflight_balance", equalTo(0));
    balanceOf(dst).body("balance", equalTo(1500));
    as().body(Map.of("status", "void", "skip_queue", true))
        .put("/transactions/inflight/" + batch)
        .then()
        .statusCode(409)
        .body("error_detail.code", equalTo("TXN_ALREADY_COMMITTED"));
  }

  @Test
  void aBulkBatchIdIsVoided() {
    String batch = inflightBatch(true);

    as().body(Map.of("status", "void", "skip_queue", true))
        .put("/transactions/inflight/" + batch)
        .then()
        .statusCode(200)
        .body("status", equalTo("VOID"));
    balanceOf(src).body("balance", equalTo(0)).body("inflight_balance", equalTo(0));
    balanceOf(dst).body("balance", equalTo(0)).body("inflight_balance", equalTo(0));
  }

  /** POST /transactions/bulk with inflight:true, two items of 7.00 and 8.00 src → dst. */
  private String inflightBatch(boolean skipQueue) {
    List<Map<String, Object>> items = new ArrayList<>();
    for (int amount : new int[] {7, 8}) {
      Map<String, Object> t = new HashMap<>();
      t.put("amount", amount);
      t.put("precision", 100);
      t.put("currency", "USD");
      t.put("reference", "bulk_item_" + UUID.randomUUID());
      t.put("description", "bulk hold");
      t.put("source", src);
      t.put("destination", dst);
      t.put("allow_overdraft", true);
      items.add(t);
    }
    return as().body(
            Map.of(
                "atomic", true, "inflight", true, "skip_queue", skipQueue, "transactions", items))
        .post("/transactions/bulk")
        .then()
        .statusCode(201)
        .body("status", equalTo("inflight"))
        .extract()
        .path("batch_id");
  }

  private String hold() {
    Map<String, Object> body = new HashMap<>();
    body.put("amount", 100);
    body.put("precision", 100);
    body.put("currency", "USD");
    body.put("reference", "hold_" + UUID.randomUUID());
    body.put("description", "hold");
    body.put("source", src);
    body.put("destination", dst);
    body.put("allow_overdraft", true);
    body.put("inflight", true);
    body.put("skip_queue", true);
    return as().body(body)
        .post("/transactions")
        .then()
        .statusCode(201)
        .extract()
        .path("transaction_id");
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
