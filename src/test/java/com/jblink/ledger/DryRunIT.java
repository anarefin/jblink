package com.jblink.ledger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.nullValue;

import io.restassured.response.ValidatableResponse;
import io.restassured.specification.RequestSpecification;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.redisson.api.RType;
import org.redisson.api.RedissonClient;
import org.redisson.api.options.KeysScanOptions;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistrar;

/**
 * Dry runs over HTTP against PostgreSQL and Redis, no worker running (03 §10). The core invariant
 * is asserted with a {@link Footprint} taken before and after: no transaction, journal, outbox or
 * balance row, no balance {@code version} change, and no entity Redis key (locks, pending markers,
 * reservations) or queue entry. The row counts cover the whole ledger, so the class has a database
 * of its own.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(DryRunIT.Db.class)
class DryRunIT {

  static final String DATABASE = "app_dryrunit";

  /**
   * The Redis keys a request leaves behind for an entity (balance, transaction, batch): {@code
   * RedisKeys} below {@code ledger:}. Queues are counted separately; global keys (rate limits, job
   * and ShedLock locks, worker leases, the recovery log) are not a request's footprint.
   */
  static final List<String> ENTITY_KEY_PREFIXES =
      List.of(
          "ledger:lock:balance:",
          "ledger:lock:refund:",
          "ledger:lock:inflight-action:",
          "ledger:lock:atomic-batch:",
          "ledger:lock:reconciliation:",
          "ledger:inflight-action:",
          "ledger:atomic-batch",
          "ledger:hot:",
          "ledger:sweeper:",
          "ledger:monitors:");

  @TestConfiguration(proxyBeanMethods = false)
  static class Db {
    @Bean
    static DynamicPropertyRegistrar db() {
      return OwnDatabase.registrar(DATABASE);
    }
  }

  @LocalServerPort int port;
  @Autowired RedissonClient redis;

  String ledger;
  String src;
  String dst;

  @BeforeEach
  void ownBalances() {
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

  // Ticket 24's finding: PUT /transactions/inflight/{id} ignored dry_run and settled for real.
  @Test
  void anInflightDryRunSettlesNothing() {
    String h = hold(100);
    Footprint before = footprint();

    for (String status : new String[] {"commit", "void"}) {
      for (boolean skipQueue : new boolean[] {true, false}) {
        as().body(Map.of("status", status, "skip_queue", skipQueue, "dry_run", true))
            .put("/transactions/inflight/" + h)
            .then()
            .statusCode(200)
            .body("dry_run", equalTo(true))
            .body("would_apply", equalTo(true))
            .body("operation", equalTo(status))
            .body("status", equalTo(status.equals("commit") ? "APPLIED" : "VOID"))
            .body("precise_amount", equalTo(10_000));
      }
    }

    assertThat(footprint()).isEqualTo(before);
    as().get("/transactions/" + h).then().body("status", equalTo("INFLIGHT"));
    balanceOf(src).body("balance", equalTo(0)).body("inflight_balance", equalTo(-10_000));
  }

  // TestDryRunTransactionReturns200AndWritesNothing, TestDryRunTransactionDoesNotConsumeReference:
  // a sync debit is projected, 200 not 201, and its reference stays free.
  @Test
  void aSyncDebitDryRunProjectsBalancesAndWritesNothing() {
    fund(src, 100);
    Map<String, Object> body = transfer(src, dst, 30);
    body.put("allow_overdraft", false);
    body.put("skip_queue", true);
    Footprint before = footprint();

    dryRun(body)
        .body("would_apply", equalTo(true))
        .body("rejection", nullValue())
        .body("status", equalTo("APPLIED"))
        .body("reference", equalTo(body.get("reference")))
        .body("currency", equalTo("USD"))
        .body("amount", equalTo(30))
        .body("precise_amount", equalTo(3000))
        .body("precision", equalTo(100))
        .body("balances.balance_id", equalTo(List.of(src, dst)))
        .body("balances.role", equalTo(List.of("source", "destination")))
        .body("balances[0].current_balance", equalTo(10_000))
        .body("balances[0].current_available", equalTo(10_000))
        .body("balances[0].resulting_balance", equalTo(7000))
        .body("balances[0].resulting_debit_balance", equalTo(3000))
        .body("balances[1].resulting_balance", equalTo(3000))
        .body("balances[1].virtual", equalTo(false))
        .body("legs", empty());

    assertThat(footprint()).isEqualTo(before);
    body.remove("dry_run");
    as().body(body).post("/transactions").then().statusCode(201);
    balanceOf(src).body("balance", equalTo(7000));
  }

  // A queued debit is projected as the worker would apply it; nothing is stored or enqueued.
  @Test
  void aQueuedDebitDryRunStoresAndEnqueuesNothing() {
    fund(src, 100);
    Map<String, Object> body = transfer(src, dst, 30);
    body.put("allow_overdraft", false);
    body.put("scheduled_for", "2030-01-01T00:00:00Z");
    Footprint before = footprint();

    dryRun(body)
        .body("would_apply", equalTo(true))
        .body("status", equalTo("APPLIED"))
        .body("balances[0].resulting_balance", equalTo(7000))
        .body("notes", hasItem(containsString("skip_queue is false")))
        .body("notes", hasItem(containsString("scheduled_for is ignored")));

    assertThat(footprint()).isEqualTo(before);
  }

  // TestDryRunTransactionProjectsRejection, TestDryRunRejectedPreviewReportsNoStatus: a failing
  // funds or overdraft check is a 200 with the real code, no status, and unchanged balances.
  @Test
  void aFailingOverdraftIsAProjectedRejection() {
    Map<String, Object> body = transfer(src, dst, 30);
    body.put("allow_overdraft", false);
    body.put("skip_queue", true);
    Footprint before = footprint();

    dryRun(body)
        .body("would_apply", equalTo(false))
        .body("status", nullValue())
        .body("rejection.code", equalTo("TXN_INSUFFICIENT_FUNDS"))
        .body("rejection.reason", equalTo("insufficient_funds"))
        .body("rejection.message", equalTo("insufficient funds in source balance"))
        .body("balances[0].resulting_balance", equalTo(0));

    body.put("overdraft_limit", 10);
    dryRun(body)
        .body("would_apply", equalTo(false))
        .body("rejection.code", equalTo("TXN_INSUFFICIENT_FUNDS"))
        .body("rejection.reason", equalTo("overdraft_limit"))
        .body("rejection.message", equalTo("transaction exceeds overdraft limit"));

    body.put("overdraft_limit", 30);
    dryRun(body)
        .body("would_apply", equalTo(true))
        .body("balances[0].resulting_balance", equalTo(-3000));

    assertThat(footprint()).isEqualTo(before);
    body.remove("dry_run");
    body.put("overdraft_limit", 10);
    as().body(body)
        .post("/transactions")
        .then()
        .statusCode(400)
        .body("error_detail.code", equalTo("TXN_INSUFFICIENT_FUNDS"));
  }

  // Ticket 16 (D-14): the sync projection subtracts the source's queued debits, as the real sync
  // path does, so it agrees with the real outcome.
  @Test
  void theSyncProjectionSubtractsQueuedDebits() {
    fund(src, 100);
    Map<String, Object> queued = transfer(src, dst, 80);
    queued.put("allow_overdraft", false);
    as().body(queued)
        .post("/transactions")
        .then()
        .statusCode(201)
        .body("status", equalTo("QUEUED"));
    Map<String, Object> body = transfer(src, dst, 50);
    body.put("allow_overdraft", false);
    body.put("skip_queue", true);
    Footprint before = footprint();

    dryRun(body)
        .body("would_apply", equalTo(false))
        .body("rejection.code", equalTo("TXN_INSUFFICIENT_FUNDS"))
        .body("balances[0].current_balance", equalTo(10_000))
        .body("balances[0].current_available", equalTo(2000));

    assertThat(footprint()).isEqualTo(before);
    body.remove("dry_run");
    as().body(body)
        .post("/transactions")
        .then()
        .statusCode(400)
        .body("error_detail.code", equalTo("TXN_INSUFFICIENT_FUNDS"));
  }

  // TestPreviewTransactionVirtualIndicatorIsNotCreated.
  @Test
  void aMissingIndicatorIsProjectedVirtualAndNotCreated() {
    String indicator = "@dry_" + UUID.randomUUID().toString().substring(0, 8);
    Map<String, Object> body = transfer(src, indicator, 30);
    body.put("skip_queue", true);
    Footprint before = footprint();

    dryRun(body)
        .body("would_apply", equalTo(true))
        .body("balances[1].balance_id", equalTo(indicator))
        .body("balances[1].virtual", equalTo(true))
        .body("balances[1].currency", equalTo("USD"))
        .body("balances[1].current_balance", equalTo(0))
        .body("balances[1].resulting_balance", equalTo(3000));

    assertThat(footprint()).isEqualTo(before);
    as().get("/balances/indicator/" + indicator + "/currency/USD").then().statusCode(404);
  }

  // TestDryRunAndRealAgreeOnMissingBalance, TestDryRunAndRealAgreeOnValidationFailure.
  @Test
  void requestAndLookupFailuresAgreeWithTheRealCall() {
    Map<String, Object> missing = transfer("bln_absent_" + UUID.randomUUID(), dst, 1);
    missing.put("skip_queue", true);
    String real =
        as().body(missing).post("/transactions").then().statusCode(404).extract().asString();
    missing.put("dry_run", true);
    String preview =
        as().body(missing).post("/transactions").then().statusCode(404).extract().asString();
    assertThat(code(preview)).isEqualTo(code(real)).isEqualTo("BAL_NOT_FOUND");

    Map<String, Object> invalid = transfer(src, dst, 1);
    invalid.remove("destination");
    invalid.put("skip_queue", true);
    String realInvalid =
        as().body(invalid).post("/transactions").then().statusCode(400).extract().asString();
    invalid.put("dry_run", true);
    String previewInvalid =
        as().body(invalid).post("/transactions").then().statusCode(400).extract().asString();
    assertThat(previewInvalid).isEqualTo(realInvalid);
  }

  // D-1, D-15 and a used reference (TestPreviewTransactionRejectsReferenceInUse): data, not
  // errors. With replay on, the same request is a replay and a different one a mismatch.
  @Test
  void currencyPrecisionAndReferenceFailuresAreRejections() {
    fund(src, 100);
    Map<String, Object> eur = transfer(src, dst, 1);
    eur.put("currency", "EUR");
    eur.put("skip_queue", true);
    dryRun(eur)
        .body("would_apply", equalTo(false))
        .body("rejection.code", equalTo("TXN_VALIDATION_ERROR"))
        .body("rejection.message", containsString("currency mismatch"));

    Map<String, Object> precision = transfer(src, dst, 1);
    precision.put("precision", 1000);
    precision.put("skip_queue", true);
    dryRun(precision)
        .body("rejection.code", equalTo("TXN_VALIDATION_ERROR"))
        .body("rejection.message", containsString("precision mismatch"));

    Map<String, Object> used = transfer(src, dst, 1);
    used.put("skip_queue", true);
    String id =
        as().body(used)
            .post("/transactions")
            .then()
            .statusCode(201)
            .extract()
            .path("transaction_id");
    Footprint before = footprint();
    dryRun(used)
        .body("would_apply", equalTo(false))
        .body("rejection", nullValue())
        .body("notes", hasItem(containsString(id)));
    used.put("amount", 2);
    dryRun(used)
        .body("would_apply", equalTo(false))
        .body("rejection.code", equalTo("TXN_IDEMPOTENCY_MISMATCH"));
    assertThat(footprint()).isEqualTo(before);
  }

  // SP-1, 03 §5: every leg with its amount, summing to the total exactly as the real split.
  @Test
  void aSplitDryRunListsEveryLegAndWritesNothing() {
    String a = balance();
    String b = balance();
    String c = balance();
    Map<String, Object> body = transfer(src, "", 100.01);
    body.remove("destination");
    body.put("skip_queue", true);
    body.put(
        "destinations",
        List.of(
            Map.of("identifier", a, "distribution", "33.33%"),
            Map.of("identifier", b, "distribution", "10"),
            Map.of("identifier", c, "distribution", "left")));
    Footprint before = footprint();

    ValidatableResponse r =
        dryRun(body)
            .body("would_apply", equalTo(true))
            .body("precise_amount", equalTo(10_001))
            .body("legs.identifier", equalTo(List.of(a, b, c)))
            .body("legs.role", equalTo(List.of("destination", "destination", "destination")))
            .body("legs[1].precise_amount", equalTo(1000))
            .body("balances[0].balance_id", equalTo(src))
            .body("balances[0].resulting_balance", equalTo(-10_001));
    List<Integer> legs = r.extract().jsonPath().getList("legs.precise_amount", Integer.class);
    assertThat(legs.stream().mapToInt(Integer::intValue).sum()).isEqualTo(10_001);
    List<String> references = r.extract().jsonPath().getList("legs.reference");
    assertThat(references)
        .containsExactly(
            body.get("reference") + "_1",
            body.get("reference") + "_2",
            body.get("reference") + "_3");
    assertThat(footprint()).isEqualTo(before);

    body.remove("dry_run");
    as().body(body).post("/transactions").then().statusCode(201);
    for (int i = 0; i < 3; i++) {
      as().get("/transactions/reference/" + references.get(i))
          .then()
          .statusCode(200)
          .body("precise_amount", equalTo(legs.get(i)));
    }

    Map<String, Object> bad = transfer(src, "", 10);
    bad.remove("destination");
    bad.put("skip_queue", true);
    bad.put(
        "destinations",
        List.of(
            Map.of("identifier", a, "distribution", "80%"),
            Map.of("identifier", b, "distribution", "30%")));
    dryRun(bad)
        .body("would_apply", equalTo(false))
        .body("rejection.code", equalTo("TXN_INVALID_DISTRIBUTION"));
  }

  // A sync split stops at its first failing leg; the legs before it are projected.
  @Test
  void aSyncSplitStopsAtTheFirstFailingLeg() {
    fund(src, 10);
    String a = balance();
    Map<String, Object> body = transfer("", dst, 30);
    body.remove("source");
    body.put("skip_queue", true);
    body.put("allow_overdraft", false);
    body.put(
        "sources",
        List.of(
            Map.of("identifier", src, "distribution", "10"),
            Map.of("identifier", a, "distribution", "left")));
    Footprint before = footprint();

    dryRun(body)
        .body("would_apply", equalTo(false))
        .body("rejection.code", equalTo("TXN_INSUFFICIENT_FUNDS"))
        .body("legs.identifier", equalTo(List.of(src)))
        .body("notes", hasItem(containsString("stay applied")));
    assertThat(footprint()).isEqualTo(before);
  }

  // TestDryRunRefundProjectsReversal: the reversal is projected and the parent stays refundable.
  @Test
  void aRefundDryRunProjectsTheReversalAndLeavesItRefundable() {
    Map<String, Object> pay = transfer(src, dst, 40);
    pay.put("skip_queue", true);
    String id =
        as().body(pay)
            .post("/transactions")
            .then()
            .statusCode(201)
            .extract()
            .path("transaction_id");
    Footprint before = footprint();

    for (boolean skipQueue : new boolean[] {true, false}) {
      as().body(Map.of("dry_run", true, "skip_queue", skipQueue))
          .post("/refund-transaction/" + id)
          .then()
          .statusCode(200)
          .body("dry_run", equalTo(true))
          .body("would_apply", equalTo(true))
          .body("status", equalTo("APPLIED"))
          .body("reference", equalTo(id + "_refund"))
          .body("precise_amount", equalTo(4000))
          .body("balances.balance_id", equalTo(List.of(dst, src)))
          .body("balances[0].resulting_balance", equalTo(0))
          .body("balances[1].resulting_balance", equalTo(0))
          .body("notes", hasItem(containsString("projected refund of transaction " + id)));
    }
    assertThat(footprint()).isEqualTo(before);

    as().body(Map.of("skip_queue", true)).post("/refund-transaction/" + id).then().statusCode(201);
    as().body(Map.of("dry_run", true, "skip_queue", true))
        .post("/refund-transaction/" + id)
        .then()
        .statusCode(200)
        .body("would_apply", equalTo(false))
        .body("rejection.code", equalTo("TXN_ALREADY_REFUNDED"));
    as().body(Map.of("dry_run", true))
        .post("/refund-transaction/txn_absent")
        .then()
        .statusCode(404)
        .body("error_detail.code", equalTo("TXN_NOT_FOUND"));
  }

  // TestDryRunInflightRejectsOverLimitAmount, TestDryRunInflightVoidIgnoresAmount,
  // TestDryRunInflightRejectsUnknownStatus, and a pending queued action.
  @Test
  void inflightDryRunsProjectRejectionsAsTheRealPath() {
    String h = hold(100);
    as().body(Map.of("status", "commit", "amount", 999_999, "skip_queue", true, "dry_run", true))
        .put("/transactions/inflight/" + h)
        .then()
        .statusCode(200)
        .body("would_apply", equalTo(false))
        .body("rejection.code", equalTo("TXN_COMMIT_AMOUNT_EXCEEDED"))
        .body(
            "rejection.message",
            containsString("cannot commit more than the original transaction amount"));
    as().body(Map.of("status", "commit", "amount", 30, "skip_queue", true, "dry_run", true))
        .put("/transactions/inflight/" + h)
        .then()
        .statusCode(200)
        .body("would_apply", equalTo(true))
        .body("precise_amount", equalTo(3000))
        .body("amount", equalTo(30))
        .body("balances[0].resulting_inflight_debit_balance", equalTo(7000))
        .body("balances[0].resulting_debit_balance", equalTo(3000));
    as().body(Map.of("status", "void", "amount", 5, "skip_queue", true, "dry_run", true))
        .put("/transactions/inflight/" + h)
        .then()
        .statusCode(200)
        .body("precise_amount", equalTo(10_000))
        .body("notes", hasItem(containsString("amount is ignored when voiding")));
    as().body(Map.of("status", "settle", "dry_run", true))
        .put("/transactions/inflight/" + h)
        .then()
        .statusCode(400)
        .body("error_detail.code", equalTo("TXN_INVALID_STATUS_ACTION"));

    as().body(Map.of("status", "commit")).put("/transactions/inflight/" + h).then().statusCode(200);
    Footprint before = footprint();
    as().body(Map.of("status", "void", "dry_run", true))
        .put("/transactions/inflight/" + h)
        .then()
        .statusCode(200)
        .body("would_apply", equalTo(false))
        .body("rejection.code", equalTo("GEN_CONFLICT"));
    assertThat(footprint()).isEqualTo(before);

    String voided = hold(10);
    as().body(Map.of("status", "void", "skip_queue", true))
        .put("/transactions/inflight/" + voided)
        .then()
        .statusCode(200);
    as().body(Map.of("status", "commit", "skip_queue", true, "dry_run", true))
        .put("/transactions/inflight/" + voided)
        .then()
        .statusCode(200)
        .body("would_apply", equalTo(false))
        .body("rejection.code", equalTo("TXN_ALREADY_VOIDED"));
    as().body(Map.of("status", "commit", "dry_run", true))
        .put("/transactions/inflight/txn_absent")
        .then()
        .statusCode(404)
        .body("error_detail.code", equalTo("TXN_NOT_FOUND"));
  }

  // TestDryRunBulkCumulativeCatchesIntraBatchShortfall, TestDryRunBulkWritesNothing.
  @Test
  void aCumulativeBulkDryRunCatchesAnIntraBatchShortfall() {
    fund(src, 100);
    List<Map<String, Object>> items = new ArrayList<>();
    for (int amount : new int[] {60, 60, 10}) {
      Map<String, Object> item = transfer(src, dst, amount);
      item.put("allow_overdraft", false);
      items.add(item);
    }
    Footprint before = footprint();

    as().body(Map.of("dry_run", true, "skip_queue", true, "atomic", true, "transactions", items))
        .post("/transactions/bulk")
        .then()
        .statusCode(200)
        .body("dry_run", equalTo(true))
        .body("would_apply", equalTo(false))
        .body("cumulative", equalTo(true))
        .body("atomic", equalTo(true))
        .body("results.would_apply", equalTo(List.of(true, false, false)))
        .body("results[0].balances[0].current_balance", equalTo(10_000))
        .body("results[0].balances[0].resulting_balance", equalTo(4000))
        .body("results[1].rejection.code", equalTo("TXN_INSUFFICIENT_FUNDS"))
        .body("results[2].rejection", nullValue())
        .body("results[2].notes", hasItem(containsString("not attempted")))
        .body("balances[0].balance_id", equalTo(src))
        .body("balances[0].resulting_balance", equalTo(4000))
        .body("notes", hasItem(containsString("refunded or voided (atomic)")));

    as().body(Map.of("dry_run", true, "transactions", items, "run_async", true))
        .post("/transactions/bulk")
        .then()
        .statusCode(200)
        .body("cumulative", equalTo(false))
        .body("results.would_apply", equalTo(List.of(true, true, true)))
        .body("balances", empty())
        .body("notes", hasItem(containsString("independently")))
        .body("notes", hasItem(containsString("run_async is ignored")));

    List<Map<String, Object>> dup = List.of(items.get(2), items.get(2));
    as().body(Map.of("dry_run", true, "skip_queue", true, "transactions", dup))
        .post("/transactions/bulk")
        .then()
        .statusCode(200)
        .body("results[1].rejection.code", equalTo("TXN_DUPLICATE_REFERENCE"));
    assertThat(footprint()).isEqualTo(before);
  }

  // TestDryRunBulkInflightWritesNothing, TestDryRunBulkInflightReportsRepeatedID.
  @Test
  void aBulkInflightDryRunSettlesNothing() {
    String h = hold(50);
    String other = hold(20);
    Footprint before = footprint();

    as().body(
            Map.of(
                "dry_run",
                true,
                "skip_queue",
                true,
                "transactions",
                List.of(
                    Map.of("transaction_id", h),
                    Map.of("transaction_id", h),
                    Map.of("transaction_id", other, "amount", 5),
                    Map.of("transaction_id", "txn_absent"))))
        .post("/transactions/inflight/bulk/commit")
        .then()
        .statusCode(200)
        .body("dry_run", equalTo(true))
        .body("would_apply", equalTo(false))
        .body("cumulative", equalTo(false))
        .body("results.would_apply", equalTo(List.of(true, true, true, false)))
        .body("results[2].precise_amount", equalTo(500))
        .body("results[3].rejection.code", equalTo("TXN_NOT_FOUND"))
        .body("notes", hasItem(containsString("appears more than once")));
    as().body(Map.of("dry_run", true, "transaction_ids", List.of(h, other)))
        .post("/transactions/inflight/bulk/void")
        .then()
        .statusCode(200)
        .body("results.operation", equalTo(List.of("void", "void")))
        .body("results.status", equalTo(List.of("VOID", "VOID")));

    assertThat(footprint()).isEqualTo(before);
    as().get("/transactions/" + h).then().body("status", equalTo("INFLIGHT"));
  }

  // Contract (03 §10, API-4): every key, always present, integer amounts as JSON numbers.
  @Test
  void thePreviewShapeIsStable() {
    Map<String, Object> body = transfer(src, dst, 1);
    body.put("skip_queue", true);
    Map<String, Object> preview = dryRun(body).extract().jsonPath().getMap("$");
    assertThat(preview)
        .containsOnlyKeys(
            "dry_run",
            "would_apply",
            "rejection",
            "operation",
            "status",
            "reference",
            "currency",
            "amount",
            "precise_amount",
            "precision",
            "balances",
            "legs",
            "notes");
    assertThat(preview.get("precise_amount")).isInstanceOf(Integer.class);
    assertThat(preview.get("precision")).isInstanceOf(Integer.class);
    @SuppressWarnings("unchecked")
    Map<String, Object> balance = ((List<Map<String, Object>>) preview.get("balances")).getFirst();
    assertThat(balance)
        .containsOnlyKeys(
            "balance_id",
            "role",
            "currency",
            "virtual",
            "current_balance",
            "current_available",
            "current_credit_balance",
            "current_debit_balance",
            "current_inflight_debit_balance",
            "current_inflight_credit_balance",
            "resulting_balance",
            "resulting_available",
            "resulting_credit_balance",
            "resulting_debit_balance",
            "resulting_inflight_debit_balance",
            "resulting_inflight_credit_balance");
    assertThat(balance.get("resulting_balance")).isInstanceOf(Integer.class);
  }

  // Audit: dry_run is a request option; an item's own on a real batch is refused, never ignored.
  @Test
  void anItemLevelDryRunOnARealBatchIsRefused() {
    String h = hold(10);
    Map<String, Object> item = transfer(src, dst, 1);
    item.put("dry_run", true);
    Footprint before = footprint();

    as().body(Map.of("skip_queue", true, "transactions", List.of(item)))
        .post("/transactions/bulk")
        .then()
        .statusCode(400)
        .body("error_detail.code", equalTo("TXN_VALIDATION_ERROR"))
        .body("errors.'transactions[0].dry_run'", containsString("top level"));
    as().body(
            Map.of(
                "skip_queue",
                true,
                "transactions",
                List.of(Map.of("transaction_id", h, "dry_run", true))))
        .post("/transactions/inflight/bulk/commit")
        .then()
        .statusCode(400)
        .body("error", containsString("transactions[0]: dry_run applies to the whole request"));
    as().body(Map.of("dry_run", true, "skip_queue", true, "transactions", List.of(item)))
        .post("/transactions/bulk")
        .then()
        .statusCode(200)
        .body("would_apply", equalTo(true));

    assertThat(footprint()).isEqualTo(before);
  }

  // The footprint is sensitive enough to see what a real call leaves behind.
  @Test
  void theFootprintSeesRealWrites() {
    Footprint empty = footprint();
    Map<String, Object> sync = transfer(src, dst, 1);
    sync.put("skip_queue", true);
    as().body(sync).post("/transactions").then().statusCode(201);
    Footprint afterSync = footprint();
    assertThat(afterSync.rows()).isNotEqualTo(empty.rows());
    assertThat(afterSync.balanceVersions()).isGreaterThan(empty.balanceVersions());

    as().body(transfer(src, dst, 1)).post("/transactions").then().statusCode(201);
    assertThat(footprint().queues()).isNotEqualTo(afterSync.queues());

    String h = hold(1);
    Footprint held = footprint();
    as().body(Map.of("status", "commit")).put("/transactions/inflight/" + h).then().statusCode(200);
    assertThat(footprint().keys()).isNotEqualTo(held.keys());
  }

  // ---------------------------------------------------------------------------------------------

  private ValidatableResponse dryRun(Map<String, Object> body) {
    Map<String, Object> withFlag = new HashMap<>(body);
    withFlag.put("dry_run", true);
    return as().body(withFlag)
        .post("/transactions")
        .then()
        .statusCode(200)
        .body("dry_run", equalTo(true));
  }

  /** Credits {@code balanceId} with {@code amount}.00 from {@code @World}. */
  private void fund(String balanceId, int amount) {
    Map<String, Object> body = transfer("@World", balanceId, amount);
    body.put("skip_queue", true);
    as().body(body).post("/transactions").then().statusCode(201);
  }

  private static String code(String body) {
    return io.restassured.path.json.JsonPath.from(body).getString("error_detail.code");
  }

  // ---------------------------------------------------------------------------------------------

  /**
   * What a request can leave behind: the ledger's rows, the sum of its balance versions, its entity
   * Redis keys, and the size of every queue structure.
   */
  record Footprint(
      Map<String, Long> rows,
      long balanceVersions,
      TreeSet<String> keys,
      Map<String, Long> queues) {}

  Footprint footprint() {
    awaitOutboxDrained();
    Map<String, Long> rows = new TreeMap<>();
    for (String table : new String[] {"transactions", "transaction_journal", "outbox_events"}) {
      rows.put(table, scalar("SELECT count(*) FROM ledger." + table));
    }
    rows.put("balances", scalar("SELECT count(*) FROM ledger.balances"));
    long versions = scalar("SELECT coalesce(sum(version), 0) FROM ledger.balances");
    TreeSet<String> keys = new TreeSet<>();
    for (String key : redis.getKeys().getKeys(KeysScanOptions.defaults().pattern("ledger:*"))) {
      if (ENTITY_KEY_PREFIXES.stream().anyMatch(key::startsWith)) {
        keys.add(key);
      }
    }
    Map<String, Long> queues = new TreeMap<>();
    for (String key : redis.getKeys().getKeys(KeysScanOptions.defaults().pattern("ledger:q:*"))) {
      RType type = redis.getKeys().getType(key);
      if (type == null) {
        continue;
      }
      long size =
          switch (type) {
            case STREAM -> redis.getStream(key).size();
            case ZSET -> redis.getScoredSortedSet(key).size();
            case LIST -> redis.getList(key).size();
            case SET -> redis.getSet(key).size();
            default -> -1;
          };
      queues.put(key, size);
    }
    return new Footprint(rows, versions, keys, queues);
  }

  private void awaitOutboxDrained() {
    await()
        .atMost(Duration.ofSeconds(20))
        .until(() ->
            scalar(
                    "SELECT count(*) FROM ledger.outbox_events"
                        + " WHERE status IN ('pending', 'processing')")
                == 0);
  }

  private long scalar(String sql) {
    try (Connection c = OwnDatabase.superuser(DATABASE);
        PreparedStatement ps = c.prepareStatement(sql)) {
      try (ResultSet rs = ps.executeQuery()) {
        rs.next();
        return rs.getLong(1);
      }
    } catch (SQLException e) {
      throw new IllegalStateException(e);
    }
  }

  /** A sync hold of {@code amount}.00 src → dst at precision 100. */
  private String hold(int amount) {
    Map<String, Object> body = transfer(src, dst, amount);
    body.put("inflight", true);
    body.put("skip_queue", true);
    return as().body(body)
        .post("/transactions")
        .then()
        .statusCode(201)
        .extract()
        .path("transaction_id");
  }

  private static Map<String, Object> transfer(String source, String destination, Number amount) {
    Map<String, Object> body = new HashMap<>();
    body.put("amount", amount);
    body.put("precision", 100);
    body.put("currency", "USD");
    body.put("reference", "ref_" + UUID.randomUUID());
    body.put("description", "dry run");
    body.put("source", source);
    body.put("destination", destination);
    body.put("allow_overdraft", true);
    return body;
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
    return TestCallers.as(port);
  }
}
