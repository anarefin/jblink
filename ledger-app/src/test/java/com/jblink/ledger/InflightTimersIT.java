package com.jblink.ledger;

import static io.restassured.RestAssured.given;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.equalTo;

import com.jblink.ledger.queue.consumer.PartitionWorker;
import io.restassured.http.ContentType;
import io.restassured.specification.RequestSpecification;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.annotation.DirtiesContext;

/**
 * Ticket 21 end to end with the worker on (10 §4 "inflight with auto-expiry"): a hold placed with
 * {@code inflight_expiry_date} or {@code inflight_commit_date} is resolved by the ledger with no
 * further call, on the sync and the queued path: outbox, {@code ledger:q:inflight-delayed}, the
 * {@code inflight-delayed} mover, {@code ledger:q:inflight-expiry} and its consumers.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "ledger.security.platform-admin-key=" + InflightTimersIT.PLATFORM_KEY,
      "ledger.tenancy.master-key-bcrypt-cost=4",
      "ledger.queue.worker.enabled=true",
      "ledger.queue.worker.instance-id=inflight-timers-it",
      "ledger.queue.worker.rebalance-interval=300ms",
      "ledger.queue.worker.visibility-timeout=1s"
    })
@Import(com.jblink.ledger.testsupport.LedgerContainersConfiguration.class)
@DirtiesContext
class InflightTimersIT {

  static final String PLATFORM_KEY = "platform-it-key-inflight-timers-0123";

  @LocalServerPort int port;
  @Autowired PartitionWorker worker;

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
    await().atMost(Duration.ofSeconds(10)).until(() -> worker.heldPartitions().size() == 20);
  }

  // Jblink TestInflightTransactionWithExpiry (sync): the hold is voided at its expiry date.
  @Test
  void aSyncHoldIsVoidedAtItsExpiryDate() {
    String id = record(hold(true, soon(), null));
    as().get("/balances/" + src).then().body("inflight_debit_balance", equalTo(10_000));

    await()
        .atMost(Duration.ofSeconds(20))
        .untilAsserted(() ->
            as().get("/transactions/reference/" + id + "_void_timer")
                .then()
                .statusCode(200)
                .body("status", equalTo("VOID"))
                .body("precise_amount", equalTo(10_000)));
    assertReleased(0);
    // A manual void afterwards is the normal outcome, not a second effect.
    as().body(Map.of("status", "void", "skip_queue", true))
        .put("/transactions/inflight/" + id)
        .then()
        .statusCode(409)
        .body("error_detail.code", equalTo("TXN_ALREADY_VOIDED"));
  }

  // Jblink TestInflightTransactionWithCommitDate (queued): the queue copy is committed at the date.
  @Test
  void aQueuedHoldIsCommittedAtItsCommitDate() {
    String reference = "qhold_" + UUID.randomUUID();
    Map<String, Object> body = hold(false, null, soon());
    body.put("reference", reference);
    record(body);

    await()
        .atMost(Duration.ofSeconds(25))
        .untilAsserted(() ->
            as().get("/balances/" + dst)
                .then()
                .body("balance", equalTo(10_000))
                .body("inflight_credit_balance", equalTo(0)));
    String copy =
        as().get("/transactions/reference/" + reference + "_q")
            .then()
            .extract()
            .path("transaction_id");
    as().get("/transactions/reference/" + copy + "_commit_timer")
        .then()
        .statusCode(200)
        .body("status", equalTo("APPLIED"));
    as().get("/balances/" + src).then().body("inflight_debit_balance", equalTo(0));
  }

  // IF-2, IF-4: a partial commit before the expiry date; the expiry voids only the remainder.
  @Test
  void aPartiallyCommittedHoldHasOnlyItsRemainderVoided() {
    String id = record(hold(true, Instant.now().plusSeconds(4), null));
    as().body(Map.of("status", "commit", "precise_amount", 2500, "skip_queue", true))
        .put("/transactions/inflight/" + id)
        .then()
        .statusCode(200);

    await()
        .atMost(Duration.ofSeconds(25))
        .untilAsserted(() ->
            as().get("/transactions/reference/" + id + "_void_timer")
                .then()
                .statusCode(200)
                .body("precise_amount", equalTo(7500)));
    assertReleased(2500);
  }

  // A manual void before the timer fires: the timer finds the hold voided and changes nothing.
  @Test
  void aHoldVoidedByHandBeforeItsExpiryIsLeftAlone() {
    String id = record(hold(true, soon(), null));
    as().body(Map.of("status", "void", "skip_queue", true))
        .put("/transactions/inflight/" + id)
        .then()
        .statusCode(200);

    await().pollDelay(Duration.ofSeconds(5)).atMost(Duration.ofSeconds(8)).until(() -> true);
    as().get("/transactions/reference/" + id + "_void_timer").then().statusCode(404);
    assertReleased(0);
  }

  private void assertReleased(int committed) {
    as().get("/balances/" + src)
        .then()
        .body("inflight_debit_balance", equalTo(0))
        .body("balance", equalTo(-committed));
    as().get("/balances/" + dst)
        .then()
        .body("inflight_credit_balance", equalTo(0))
        .body("balance", equalTo(committed));
  }

  private static Instant soon() {
    return Instant.now().plusSeconds(2);
  }

  private String record(Map<String, Object> body) {
    return as().body(body)
        .post("/transactions")
        .then()
        .statusCode(201)
        .extract()
        .path("transaction_id");
  }

  private Map<String, Object> hold(
      boolean skipQueue, @Nullable Instant expiry, @Nullable Instant commit) {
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
    body.put("skip_queue", skipQueue);
    if (expiry != null) {
      body.put("inflight_expiry_date", expiry.truncatedTo(ChronoUnit.SECONDS).toString());
    }
    if (commit != null) {
      body.put("inflight_commit_date", commit.truncatedTo(ChronoUnit.SECONDS).toString());
    }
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
