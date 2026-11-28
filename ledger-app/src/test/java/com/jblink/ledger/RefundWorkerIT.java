package com.jblink.ledger;

import static io.restassured.RestAssured.given;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.equalTo;

import com.jblink.ledger.queue.consumer.PartitionWorker;
import io.restassured.http.ContentType;
import io.restassured.specification.RequestSpecification;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.annotation.DirtiesContext;

/**
 * Ticket 22 end to end with the worker on (10 §4 "refund of a split"; Jblink {@code
 * TestRefundWorkerFullFlow}, {@code TestRefundParentCompletesAfterOneSplitLegRefundedQueued}): a
 * queued split is applied, then refunded by its parent id through the queue, and every balance is
 * back where it started.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "ledger.security.platform-admin-key=" + RefundWorkerIT.PLATFORM_KEY,
      "ledger.tenancy.master-key-bcrypt-cost=4",
      "ledger.queue.worker.enabled=true",
      "ledger.queue.worker.instance-id=refund-worker-it",
      "ledger.queue.worker.rebalance-interval=300ms"
    })
@Import(com.jblink.ledger.testsupport.LedgerContainersConfiguration.class)
@DirtiesContext
class RefundWorkerIT {

  static final String PLATFORM_KEY = "platform-it-key-refund-worker-012345";

  @LocalServerPort int port;
  @Autowired PartitionWorker worker;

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
    await().atMost(Duration.ofSeconds(10)).until(() -> worker.heldPartitions().size() == 20);
  }

  @Test
  void aQueuedSplitIsRefundedThroughTheQueue() {
    String src = balance();
    String a = balance();
    String b = balance();
    String reference = "split_" + UUID.randomUUID();
    Map<String, Object> split = new HashMap<>();
    split.put("amount", 30);
    split.put("precision", 100);
    split.put("currency", "USD");
    split.put("reference", reference);
    split.put("description", "split");
    split.put("source", src);
    split.put("allow_overdraft", true);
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
            .body("status", equalTo("QUEUED"))
            .extract()
            .path("transaction_id");
    await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> balanceIs(src, -3000));

    as().post("/refund-transaction/" + parent)
        .then()
        .statusCode(201)
        .body("status", equalTo("QUEUED"));

    await()
        .atMost(Duration.ofSeconds(20))
        .untilAsserted(() -> {
          balanceIs(src, 0);
          balanceIs(a, 0);
          balanceIs(b, 0);
        });
  }

  // 03 §8, CG-4: a refund accepted while the original is still QUEUED is applied after it.
  @Test
  void aRefundRightBehindItsQueuedOriginalIsAppliedAfterIt() {
    String src = balance();
    String dst = balance();
    Map<String, Object> body = new HashMap<>();
    body.put("amount", 10);
    body.put("precision", 100);
    body.put("currency", "USD");
    body.put("reference", "q_" + UUID.randomUUID());
    body.put("description", "queued");
    body.put("source", src);
    body.put("destination", dst);
    body.put("allow_overdraft", true);
    String id =
        as().body(body)
            .post("/transactions")
            .then()
            .statusCode(201)
            .extract()
            .path("transaction_id");
    as().body(Map.of("skip_queue", true))
        .post("/refund-transaction/" + id)
        .then()
        .statusCode(201)
        .body("status", equalTo("QUEUED"));

    await()
        .atMost(Duration.ofSeconds(20))
        .untilAsserted(() ->
            as().get("/transactions/reference/" + id + "_refund_q")
                .then()
                .statusCode(200)
                .body("status", equalTo("APPLIED")));
    balanceIs(src, 0);
    balanceIs(dst, 0);
  }

  private void balanceIs(String id, int expected) {
    as().get("/balances/" + id).then().statusCode(200).body("balance", equalTo(expected));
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
