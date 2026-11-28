package com.jblink.ledger;

import static io.restassured.RestAssured.given;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.equalTo;

import com.jblink.ledger.queue.consumer.PartitionWorker;
import io.restassured.http.ContentType;
import io.restassured.specification.RequestSpecification;
import java.time.Duration;
import java.util.HashMap;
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
 * Ticket 20 end to end with the worker on: a queued hold lands INFLIGHT through its queue copy
 * (IF-1), and queued commits and voids are applied by the {@code ledger:q:inflight-commit}
 * consumers (IF-7). Ports Jblink {@code TestInflightTransactionFlowAsyncPolled}, {@code
 * TestCommitWorkerFullFlow} and {@code TestVoidWorkerFullFlow} over HTTP.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "ledger.security.platform-admin-key=" + InflightWorkerIT.PLATFORM_KEY,
      "ledger.tenancy.master-key-bcrypt-cost=4",
      "ledger.queue.worker.enabled=true",
      "ledger.queue.worker.instance-id=inflight-worker-it",
      "ledger.queue.worker.rebalance-interval=300ms"
    })
@Import(com.jblink.ledger.testsupport.LedgerContainersConfiguration.class)
@DirtiesContext
class InflightWorkerIT {

  static final String PLATFORM_KEY = "platform-it-key-inflight-worker-0123";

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

  // TestInflightTransactionFlowAsyncPolled + TestCommitWorkerFullFlow: a queued hold, polled
  // until its copy is INFLIGHT, then a queued partial commit by the parent's id and a queued void.
  @Test
  void aQueuedHoldIsCommittedAndVoidedByTheWorkers() {
    String src = balance();
    String dst = balance();
    String reference = "qhold_" + UUID.randomUUID();
    String parent =
        as().body(hold(reference, src, dst, false))
            .post("/transactions")
            .then()
            .statusCode(201)
            .body("status", equalTo("QUEUED"))
            .extract()
            .path("transaction_id");
    await()
        .atMost(Duration.ofSeconds(20))
        .untilAsserted(() ->
            as().get("/transactions/reference/" + reference + "_q")
                .then()
                .statusCode(200)
                .body("status", equalTo("INFLIGHT")));
    as().get("/balances/" + src).then().body("inflight_debit_balance", equalTo(10_000));

    as().body(Map.of("status", "commit", "precise_amount", 4000))
        .put("/transactions/inflight/" + parent)
        .then()
        .statusCode(200)
        .body("queued", equalTo(true));
    await()
        .atMost(Duration.ofSeconds(20))
        .untilAsserted(() -> as().get("/balances/" + dst).then().body("balance", equalTo(4000)));

    // The marker is cleared once the commit is final, so the void is accepted (not 409).
    await()
        .atMost(Duration.ofSeconds(10))
        .until(() ->
            as().body(Map.of("status", "void")).put("/transactions/inflight/" + parent).statusCode()
                == 200);
    await()
        .atMost(Duration.ofSeconds(20))
        .untilAsserted(() ->
            as().get("/balances/" + src)
                .then()
                .body("inflight_debit_balance", equalTo(0))
                .body("balance", equalTo(-4000)));
    as().get("/balances/" + dst)
        .then()
        .body("inflight_credit_balance", equalTo(0))
        .body("balance", equalTo(4000));
  }

  // TestVoidWorkerFullFlow on a sync hold.
  @Test
  void aQueuedVoidOfASyncHoldIsAppliedByTheWorkers() {
    String src = balance();
    String dst = balance();
    String id =
        as().body(hold("shold_" + UUID.randomUUID(), src, dst, true))
            .post("/transactions")
            .then()
            .statusCode(201)
            .extract()
            .path("transaction_id");

    as().body(Map.of("status", "void"))
        .put("/transactions/inflight/" + id)
        .then()
        .statusCode(200)
        .body("queued", equalTo(true));

    await()
        .atMost(Duration.ofSeconds(20))
        .untilAsserted(() ->
            as().get("/balances/" + src)
                .then()
                .body("inflight_debit_balance", equalTo(0))
                .body("balance", equalTo(0)));
  }

  private static Map<String, Object> hold(
      String reference, String source, String destination, boolean skipQueue) {
    Map<String, Object> body = new HashMap<>();
    body.put("amount", 100);
    body.put("precision", 100);
    body.put("currency", "USD");
    body.put("reference", reference);
    body.put("description", "hold");
    body.put("source", source);
    body.put("destination", destination);
    body.put("allow_overdraft", true);
    body.put("inflight", true);
    body.put("skip_queue", skipQueue);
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

  private RequestSpecification as() {
    return given().port(port).header("X-Jblink-Key", master).contentType(ContentType.JSON);
  }
}
