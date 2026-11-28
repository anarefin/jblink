package com.jblink.ledger;

import static io.restassured.RestAssured.given;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.endsWith;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.matchesPattern;
import static org.hamcrest.Matchers.nullValue;
import static org.hamcrest.Matchers.startsWith;

import io.restassured.http.ContentType;
import io.restassured.response.ValidatableResponse;
import io.restassured.specification.RequestSpecification;
import java.time.Duration;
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
 * {@code POST /transactions/bulk} over HTTP against PostgreSQL and Redis with the worker on (03
 * §11, 05 §5; ticket 23), including the end-to-end "atomic bulk rollback" scenario (10 §4) through
 * the partition worker and the Redis batch marks. Ports Jblink {@code
 * api/transaction_bulk_error_code_test.go} ({@code TestBulkMissingBalanceReportsBalanceNotFound})
 * and {@code TestWorker_AtomicBulkRefundKeepsTheBatchID}. Amounts are at precision 100.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "ledger.security.platform-admin-key=" + BulkTransactionsIT.PLATFORM_KEY,
      "ledger.tenancy.master-key-bcrypt-cost=4",
      "ledger.queue.worker.enabled=true",
      "ledger.queue.worker.instance-id=bulk-it",
      "ledger.queue.worker.rebalance-interval=300ms",
      "ledger.bulk.max-legs=50"
    })
@Import(com.jblink.ledger.testsupport.LedgerContainersConfiguration.class)
class BulkTransactionsIT {

  static final String PLATFORM_KEY = "platform-it-key-bulk-transactions-01";

  @LocalServerPort int port;

  String master;
  String ledger;
  String funding;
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
    funding = balance();
    src = balance();
    dst = balance();
    Map<String, Object> fund = item(funding, src, 100);
    fund.put("allow_overdraft", true);
    fund.put("skip_queue", true);
    as().body(fund).post("/transactions").then().statusCode(201);
  }

  // BK-3: 201 {batch_id, status, transaction_count}; items in order under the batch (BK-1).
  @Test
  void aSyncBatchIsAppliedInOrder() {
    Map<String, Object> first = item(src, dst, 10);
    Map<String, Object> second = item(src, dst, 20);

    String batch =
        bulk(Map.of("skip_queue", true, "transactions", List.of(first, second)))
            .statusCode(201)
            .body("batch_id", matchesPattern("bulk_[0-9a-f-]{36}"))
            .body("status", equalTo("applied"))
            .body("transaction_count", equalTo(2))
            .extract()
            .path("batch_id");

    byReference(first)
        .body("parent_transaction", equalTo(batch))
        .body("status", equalTo("APPLIED"))
        .body("meta_data.sequence", equalTo(1));
    byReference(second)
        .body("parent_transaction", equalTo(batch))
        .body("meta_data.sequence", equalTo(2));
    balanceOf(dst).body("balance", equalTo(3_000));
  }

  // BK-1 and the item rules; nothing is written for a refused batch.
  @Test
  void invalidBatchesAreRefusedBeforeAnythingIsWritten() {
    bulk(Map.of("transactions", List.of()))
        .statusCode(400)
        .body("error_detail.code", equalTo("TXN_BULK_EMPTY"));
    bulk(Map.of()).statusCode(400).body("error_detail.code", equalTo("TXN_BULK_EMPTY"));

    Map<String, Object> bad = item(src, dst, 10);
    bad.put("amount", -5);
    bulk(Map.of("skip_queue", true, "transactions", List.of(item(src, dst, 10), bad)))
        .statusCode(400)
        .body("error_detail.code", equalTo("TXN_INVALID_AMOUNT"))
        .body("error_detail.details.index", equalTo(1))
        .body("errors.'transactions[1].amount'", equalTo("amount cannot be negative"));

    Map<String, Object> huge = item(src, dst, 10);
    huge.put("amount", new java.math.BigDecimal("1e1000"));
    bulk(Map.of("skip_queue", true, "transactions", List.of(huge)))
        .statusCode(400)
        .body("error_detail.code", equalTo("TXN_INVALID_AMOUNT"));

    // A split item is held to the split rules (SP-2).
    Map<String, Object> split = item(src, "", 10);
    split.remove("destination");
    split.put("destinations", List.of(Map.of("identifier", dst, "distribution", "left")));
    split.put("sources", List.of(Map.of("identifier", src, "distribution", "left")));
    bulk(Map.of("skip_queue", true, "transactions", List.of(split)))
        .statusCode(400)
        .body("error_detail.code", equalTo("TXN_VALIDATION_ERROR"))
        .body("error", nullValue())
        .body("errors.'transactions[0].source'", containsString("not both"));

    // A dry run is held to the same rules: an invalid item is still 400 (ticket 25).
    bulk(Map.of("dry_run", true, "transactions", List.of(split)))
        .statusCode(400)
        .body("errors.'transactions[0].source'", containsString("not both"));
    balanceOf(dst).body("balance", equalTo(0));
  }

  // Resource caps: one request cannot fan out without bound. A split carries at most 100
  // distributions (single endpoint and bulk items alike), and a batch at most
  // ledger.bulk.max-legs legs in all (a plain item is one leg); nothing is written over either.
  @Test
  void splitFanOutIsBounded() {
    Map<String, Object> wide = item(src, "", 10);
    wide.remove("destination");
    wide.put(
        "destinations",
        java.util.stream.IntStream.range(0, 101)
            .mapToObj(i -> Map.of("identifier", "bln_" + i, "distribution", "1"))
            .toList());
    as().body(wide)
        .post("/transactions")
        .then()
        .statusCode(400)
        .body("error_detail.code", equalTo("TXN_VALIDATION_ERROR"))
        .body("errors.destinations", containsString("at most 100"));
    bulk(Map.of("skip_queue", true, "transactions", List.of(wide)))
        .statusCode(400)
        .body("error_detail.code", equalTo("TXN_BULK_LIMIT_EXCEEDED")); // 101 legs > 50

    // 2 items, 30 + 30 legs > max-legs (50).
    List<Map<String, Object>> splits = new java.util.ArrayList<>();
    for (int n = 0; n < 2; n++) {
      Map<String, Object> split = item(src, "", 60);
      split.remove("destination");
      split.put(
          "destinations",
          java.util.stream.IntStream.range(0, 30)
              .mapToObj(i -> Map.of("identifier", dst, "distribution", "1"))
              .toList());
      splits.add(split);
    }
    bulk(Map.of("skip_queue", true, "transactions", splits))
        .statusCode(400)
        .body("error_detail.code", equalTo("TXN_BULK_LIMIT_EXCEEDED"))
        .body("error", containsString("max is 50"));
    bulk(Map.of("dry_run", true, "skip_queue", true, "transactions", splits)).statusCode(400);
    balanceOf(dst).body("balance", equalTo(0));
    balanceOf(src).body("balance", equalTo(10_000));
  }

  // Jblink QueueTransaction: a split item is recorded as one item per leg under the batch, sync and
  // queued, and a dry run previews its legs.
  @Test
  void aSplitItemIsRecordedOneItemPerLeg() {
    String other = balance();
    Map<String, Object> split = item(src, "", 60);
    split.remove("destination");
    split.put(
        "destinations",
        List.of(
            Map.of("identifier", dst, "distribution", "50%"),
            Map.of("identifier", other, "distribution", "left")));

    bulk(Map.of("dry_run", true, "skip_queue", true, "transactions", List.of(split)))
        .statusCode(200)
        .body("would_apply", equalTo(true))
        .body("results[0].legs.size()", equalTo(2));
    balanceOf(dst).body("balance", equalTo(0));

    String batch =
        bulk(Map.of("skip_queue", true, "transactions", List.of(split)))
            .statusCode(201)
            .body("transaction_count", equalTo(1))
            .extract()
            .path("batch_id");
    as().get("/transactions/reference/" + split.get("reference") + "_1")
        .then()
        .statusCode(200)
        .body("parent_transaction", equalTo(batch))
        .body("meta_data.sequence", equalTo(1));
    balanceOf(dst).body("balance", equalTo(3_000));
    balanceOf(other).body("balance", equalTo(3_000));

    Map<String, Object> queued = new HashMap<>(split);
    queued.put("reference", "bulk_item_" + UUID.randomUUID());
    queued.put("amount", 20);
    bulk(Map.of("atomic", true, "transactions", List.of(queued))).statusCode(201);
    await()
        .atMost(Duration.ofSeconds(30))
        .until(() -> balanceOf(other).extract().<Integer>path("balance") == 4_000);
    balanceOf(dst).body("balance", equalTo(4_000));
  }

  // TestBulkMissingBalanceReportsBalanceNotFound: the item's own code, batch_id at the top.
  @Test
  void aMissingBalanceReportsBalanceNotFoundWithTheBatchId() {
    bulk(Map.of(
            "skip_queue",
            true,
            "transactions",
            List.of(item("bln_does_not_exist_src", "bln_does_not_exist_dst", 1))))
        .statusCode(404)
        .body("error_detail.code", equalTo("BAL_NOT_FOUND"))
        .body("batch_id", startsWith("bulk_"))
        .body("error_detail.details.batch_id", startsWith("bulk_"))
        .body("error", endsWith("Previous transactions were not rolled back."));
  }

  // 10 §4 "atomic bulk rollback", sync half: the APPLIED item is refunded and the INFLIGHT one
  // voided, and the response says so.
  @Test
  void anAtomicSyncBatchWithMixedItemsIsRolledBack() {
    Map<String, Object> applied = item(src, dst, 30);
    Map<String, Object> held = item(src, dst, 20);
    held.put("inflight", true);
    Map<String, Object> failing = item(src, dst, 500);

    bulk(Map.of(
            "atomic", true, "skip_queue", true, "transactions", List.of(applied, held, failing)))
        .statusCode(400)
        .body("error_detail.code", equalTo("TXN_INSUFFICIENT_FUNDS"))
        .body("batch_id", startsWith("bulk_"))
        .body(
            "error",
            containsString(
                "1 applied transaction(s) from this batch have been refunded and 1 inflight"
                    + " transaction(s) voided"));

    balanceOf(src).body("balance", equalTo(10_000)).body("inflight_debit_balance", equalTo(0));
    balanceOf(dst).body("balance", equalTo(0)).body("inflight_credit_balance", equalTo(0));
    String appliedId = byReference(applied).extract().path("transaction_id");
    as().get("/transactions/reference/" + appliedId + "_refund")
        .then()
        .statusCode(200)
        .body("status", equalTo("APPLIED"));
  }

  // 10 §4 "atomic bulk rollback", queued half (TestWorker_AtomicBulkRefundKeepsTheBatchID): the
  // worker rejects the second item, refunds the first and rejects the third unapplied.
  @Test
  void anAtomicQueuedBatchIsRolledBackByTheWorker() {
    Map<String, Object> first = item(src, dst, 30);
    Map<String, Object> second = item(src, dst, 500);
    Map<String, Object> third = item(src, dst, 10);

    bulk(Map.of("atomic", true, "transactions", List.of(first, second, third)))
        .statusCode(201)
        .body("status", equalTo("applied"));

    await()
        .atMost(Duration.ofSeconds(30))
        .until(() -> "REJECTED".equals(copyStatus(third)) && "REJECTED".equals(copyStatus(second)));
    await()
        .atMost(Duration.ofSeconds(30))
        .until(() -> balanceOf(dst).extract().<Integer>path("balance") == 0);
    balanceOf(src).body("balance", equalTo(10_000));
    String copy =
        as().get("/transactions/reference/" + first.get("reference") + "_q")
            .then()
            .statusCode(200)
            .body("status", equalTo("APPLIED"))
            .extract()
            .path("transaction_id");
    as().get("/transactions/reference/" + copy + "_refund")
        .then()
        .statusCode(200)
        .body("status", equalTo("APPLIED"));
    as().get("/transactions/reference/" + third.get("reference") + "_q")
        .then()
        .body(
            "meta_data.jblink_rejection_reason",
            equalTo("another transaction in this atomic batch was rejected"));
  }

  // BK-6: 202 at once, the items land in the background.
  @Test
  void anAsyncBatchIsAcceptedAndProcessedInTheBackground() {
    bulk(Map.of("run_async", true, "skip_queue", true, "transactions", List.of(item(src, dst, 10))))
        .statusCode(202)
        .body("message", equalTo("Bulk transaction processing started"))
        .body("batch_id", startsWith("bulk_"))
        .body("status", equalTo("processing"));
    await()
        .atMost(Duration.ofSeconds(20))
        .until(() -> balanceOf(dst).extract().<Integer>path("balance") == 1_000);
  }

  // 07 §5: /transactions/bulk is the transactions resource and needs :write.
  @Test
  void aReadOnlyKeyCannotSubmitABatch() {
    String reader = apiKey(List.of("transactions:read"));
    withKey(reader)
        .body(Map.of("skip_queue", true, "transactions", List.of(item(src, dst, 1))))
        .post("/transactions/bulk")
        .then()
        .statusCode(403);
  }

  private String copyStatus(Map<String, Object> item) {
    var response = as().get("/transactions/reference/" + item.get("reference") + "_q");
    return response.statusCode() == 200 ? response.path("status") : "";
  }

  private ValidatableResponse bulk(Map<String, Object> body) {
    return as().body(body).post("/transactions/bulk").then();
  }

  private ValidatableResponse byReference(Map<String, Object> item) {
    return as().get("/transactions/reference/" + item.get("reference")).then().statusCode(200);
  }

  private static Map<String, Object> item(String from, String to, int amount) {
    Map<String, Object> body = new HashMap<>();
    body.put("amount", amount);
    body.put("precision", 100);
    body.put("currency", "USD");
    body.put("reference", "bulk_item_" + UUID.randomUUID());
    body.put("description", "payout");
    body.put("source", from);
    body.put("destination", to);
    return body;
  }

  private String apiKey(List<String> scopes) {
    Map<String, Object> body = new HashMap<>();
    body.put("name", "bulk");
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
