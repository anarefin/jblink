package com.jblink.ledger;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasKey;
import static org.hamcrest.Matchers.matchesPattern;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.notNullValue;

import io.restassured.http.ContentType;
import io.restassured.response.ValidatableResponse;
import io.restassured.specification.RequestSpecification;
import java.math.BigInteger;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;

/**
 * Ticket 08 over HTTP against PostgreSQL and Redis (05 §6.1, §6.2; 03 §3-§4, §6; 04 §2; 06 §4).
 * Ports the sync scenarios of Blnk {@code api/transaction_api_test.go} (10 §4).
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "ledger.security.platform-admin-key=" + TransactionsIT.PLATFORM_KEY,
      "ledger.tenancy.master-key-bcrypt-cost=4",
      "ledger.transaction.lock-wait-timeout=300ms"
    })
@Import(com.jblink.ledger.testsupport.LedgerContainersConfiguration.class)
class TransactionsIT {

  static final String PLATFORM_KEY = "platform-it-key-transactions-0123";
  static final String UUID_V7 =
      "[0-9a-f]{8}-[0-9a-f]{4}-7[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}";

  @LocalServerPort int port;
  @Autowired RedissonClient redisson;

  String master;
  String tenantId;
  String ledger;

  @BeforeEach
  void tenant() {
    Map<String, String> created = TestTenants.create(port, PLATFORM_KEY);
    master = created.get("master_key");
    tenantId = created.get("tenant_id");
    ledger =
        as(master)
            .body(Map.of("name", "ops"))
            .post("/ledgers")
            .then()
            .statusCode(201)
            .extract()
            .path("ledger_id");
  }

  // TestRecordTransaction (skip_queue): 201 with the single APPLIED row, 05 §6.2.
  @Test
  void aSyncTransactionAnswers201WithTheAppliedRow() {
    String src = balance("USD");
    String dst = balance("USD");
    String reference = "ref_" + UUID.randomUUID();
    Map<String, Object> body = txn(src, dst, reference);
    body.put("amount", 100.25);
    body.put("allow_overdraft", true);
    body.put("meta_data", Map.of("k", "v", "inflight", "client", "atomic", true));

    ValidatableResponse r =
        as(master)
            .body(body)
            .post("/transactions")
            .then()
            .statusCode(201)
            .body("transaction_id", matchesPattern("txn_" + UUID_V7))
            .body("status", equalTo("APPLIED"))
            .body("amount", equalTo(100.25f))
            .body("amount_string", equalTo("100.25"))
            .body("precise_amount", equalTo(10025))
            .body("precision", equalTo(100))
            .body("overdraft_limit", equalTo(0))
            .body("source", equalTo(src))
            .body("destination", equalTo(dst))
            .body("reference", equalTo(reference))
            .body("currency", equalTo("USD"))
            .body("description", equalTo("payout"))
            .body("parent_transaction", equalTo(""))
            .body("hash", matchesPattern("[0-9a-f]{64}"))
            .body("allow_overdraft", equalTo(true))
            .body("inflight", equalTo(false))
            .body("skip_queue", equalTo(true))
            .body("atomic", equalTo(false))
            .body("created_at", matchesPattern(".*Z"))
            // D-9: flags are server-owned; allow_overdraft is mirrored, the rest removed.
            .body("meta_data", equalTo(Map.of("k", "v", "allow_overdraft", true)))
            .body("$", not(hasKey("sources")))
            .body("$", not(hasKey("destinations")))
            .body("$", not(hasKey("scheduled_for")))
            .body("$", not(hasKey("inflight_expiry_date")))
            .body("$", not(hasKey("inflight_commit_date")))
            .body("$", not(hasKey("chain_hash")))
            .body("$", not(hasKey("request_fingerprint")));
    assertThat(r.extract().<String>path("effective_date"))
        .isEqualTo(r.extract().<String>path("created_at"));

    balanceOf(src).body("debit_balance", equalTo(10025)).body("balance", equalTo(-10025));
    balanceOf(dst)
        .body("credit_balance", equalTo(10025))
        .body("balance", equalTo(10025))
        .body("version", equalTo(2))
        .body("precision", equalTo(100));
  }

  // AM-4, AM-5: precise_amount in, exact amount out, beyond 64 bits; an empty meta_data is omitted.
  @Test
  void aPreciseAmountComesBackWithItsExactDecimal() {
    String src = balance("BTC");
    String dst = balance("BTC");
    BigInteger huge = new BigInteger("123456789012345678901234567890");
    Map<String, Object> body = txn(src, dst, "ref_" + UUID.randomUUID());
    body.put("currency", "BTC");
    body.put("precise_amount", huge);
    body.put("precision", 100000000);
    body.put("allow_overdraft", true);
    String json =
        as(master).body(body).post("/transactions").then().statusCode(201).extract().asString();

    assertThat(json)
        .contains("\"precise_amount\":" + huge)
        .contains("\"amount_string\":\"1234567890123456789012.3456789\"")
        .contains("\"amount\":1234567890123456789012.3456789")
        .contains("\"meta_data\":{\"allow_overdraft\":true}");
  }

  // @indicator auto-creation in the general ledger (03 §3 step 3).
  @Test
  void anIndicatorSourceIsCreatedInTheGeneralLedger() {
    String dst = balance("NGN");
    Map<String, Object> body = txn("@World", dst, "ref_" + UUID.randomUUID());
    body.put("currency", "NGN");
    body.put("amount", 100);
    body.put("allow_overdraft", true);
    String world =
        as(master)
            .body(body)
            .post("/transactions")
            .then()
            .statusCode(201)
            .body("source", matchesPattern("bln_" + UUID_V7))
            .extract()
            .path("source");
    as(master)
        .get("/balances/indicator/@World/currency/NGN")
        .then()
        .statusCode(200)
        .body("balance_id", equalTo(world))
        .body("ledger_id", equalTo("general_ledger_id"))
        .body("balance", equalTo(-10000))
        .body("precision", equalTo(100));
  }

  // 05 §6.1, AM-2, AM-3, AM-6, AM-7, TXN-2 (api/model/model.go:227).
  @ParameterizedTest(name = "{0}")
  @CsvSource(
      delimiter = '|',
      value = {
        "both amounts | {\"amount\": 1, \"precise_amount\": 100} | amount | TXN_INVALID_AMOUNT",
        "no amount | {} | amount | TXN_INVALID_AMOUNT",
        "zero amount | {\"amount\": 0} | amount | TXN_INVALID_AMOUNT",
        "negative amount | {\"amount\": -5} | amount | TXN_INVALID_AMOUNT",
        "zero precise amount | {\"precise_amount\": 0} | amount | TXN_INVALID_AMOUNT",
        "16 significant digits | {\"amount\": 12345678901234567} | amount | TXN_INVALID_AMOUNT",
        "fractional precise amount | {\"precise_amount\": 10.5} | amount | TXN_INVALID_AMOUNT",
        "fractional precision | {\"amount\": 1, \"precision\": 10.5} | precision"
            + " | TXN_PRECISION_NOT_INTEGER",
        "negative precision | {\"amount\": 1, \"precision\": -100} | precision"
            + " | TXN_VALIDATION_ERROR",
        "missing reference | {\"amount\": 1, \"reference\": \"\"} | reference"
            + " | TXN_VALIDATION_ERROR",
        "missing description | {\"amount\": 1, \"description\": null} | description"
            + " | TXN_VALIDATION_ERROR",
        "missing currency | {\"amount\": 1, \"currency\": \"\"} | currency | TXN_VALIDATION_ERROR",
        "missing source | {\"amount\": 1, \"source\": \"\"} | source | TXN_VALIDATION_ERROR",
        "same balance | {\"amount\": 1, \"destination\": \"bln_a\"} | destination"
            + " | TXN_VALIDATION_ERROR",
        "bad scheduled date | {\"amount\": 1, \"scheduled_for\": \"2024-04-22 15:28\"}"
            + " | scheduled_for | TXN_VALIDATION_ERROR",
        "bad effective date | {\"amount\": 1, \"effective_date\": \"yesterday\"} | effective_date"
            + " | TXN_VALIDATION_ERROR",
        "bad expiry date | {\"amount\": 1, \"inflight_expiry_date\": \"2024-04-22\"}"
            + " | inflight_expiry_date | TXN_VALIDATION_ERROR",
      })
  void anInvalidRequestIs400WithTheLegacyErrorsKey(
      String scenario, String overrides, String field, String code) {
    Map<String, Object> body = new HashMap<>();
    body.put("reference", "ref_" + UUID.randomUUID());
    body.put("description", "payout");
    body.put("currency", "USD");
    body.put("source", "bln_a");
    body.put("destination", "bln_b");
    body.put("skip_queue", true);
    body.putAll(io.restassured.path.json.JsonPath.from(overrides).getMap("$"));
    as(master)
        .body(body)
        .post("/transactions")
        .then()
        .statusCode(400)
        .body("errors." + field, notNullValue())
        .body("$", not(hasKey("error")))
        .body("error_detail.code", equalTo(code));
  }

  // Fix 08 amount bounds: a few bytes of exponent must not expand into a billion-digit number.
  @ParameterizedTest(name = "{0}")
  @CsvSource(
      delimiter = '|',
      value = {
        "huge amount | \"amount\": 1e999999999 | amount | TXN_INVALID_AMOUNT",
        "tiny amount | \"amount\": 1e-999999999 | amount | TXN_INVALID_AMOUNT",
        "huge negative amount | \"amount\": -1e999999999 | amount | TXN_INVALID_AMOUNT",
        "huge precise amount | \"precise_amount\": 1e999999999 | amount | TXN_INVALID_AMOUNT",
        "79-digit precise amount | \"precise_amount\": "
            + "1234567890123456789012345678901234567890123456789012345678901234567890123456789"
            + " | amount | TXN_INVALID_AMOUNT",
        "huge precision | \"amount\": 1, \"precision\": 1e999999999 | precision"
            + " | TXN_PRECISION_NOT_INTEGER",
        "huge overdraft limit | \"amount\": 1, \"overdraft_limit\": 1e999999999"
            + " | overdraft_limit | TXN_VALIDATION_ERROR",
      })
  void anAmountOutsideTheMagnitudeWindowIs400Quickly(
      String scenario, String fields, String field, String code) {
    String body =
        "{\"reference\": \"ref_"
            + UUID.randomUUID()
            + "\", \"description\": \"payout\", \"currency\": \"USD\","
            + " \"source\": \"bln_a\", \"destination\": \"bln_b\", \"skip_queue\": true, "
            + fields
            + "}";
    org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(
        Duration.ofSeconds(2),
        () ->
            as(master)
                .body(body)
                .post("/transactions")
                .then()
                .statusCode(400)
                .body("errors." + field, notNullValue())
                .body("error_detail.code", equalTo(code)));
  }

  @Test
  void aBalancePrecisionOutsideTheMagnitudeWindowIs400Quickly() {
    org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(
        Duration.ofSeconds(2),
        () ->
            as(master)
                .body(
                    "{\"ledger_id\": \""
                        + ledger
                        + "\", \"currency\": \"USD\","
                        + " \"precision\": 1e999999999}")
                .post("/balances")
                .then()
                .statusCode(400)
                .body("errors.precision", notNullValue()));
  }

  // The 78-digit maximum still records, and an ordinary amount is unaffected.
  @Test
  void aSeventyEightDigitPreciseAmountStillRecords() {
    String max = "9".repeat(78);
    Map<String, Object> body = txn(balance("USD"), balance("USD"), "ref_" + UUID.randomUUID());
    body.put("allow_overdraft", true);
    StringBuilder raw = new StringBuilder("{");
    for (Map.Entry<String, Object> e : body.entrySet()) {
      Object v = e.getValue();
      raw.append('"').append(e.getKey()).append("\": ");
      raw.append(v instanceof String str ? "\"" + str + "\"" : String.valueOf(v)).append(", ");
    }
    raw.append("\"precise_amount\": ").append(max).append('}');
    String response =
        as(master)
            .body(raw.toString())
            .post("/transactions")
            .then()
            .statusCode(201)
            .extract()
            .asString();
    assertThat(response).contains("\"precise_amount\":" + max);
  }

  @Test
  void blnksAmountMessagesAreKept() {
    Map<String, Object> body = txn("bln_a", "bln_b", "ref_" + UUID.randomUUID());
    body.put("amount", 1);
    body.put("precise_amount", 100);
    as(master)
        .body(body)
        .post("/transactions")
        .then()
        .statusCode(400)
        .body(
            "errors.amount",
            equalTo("either amount or precise_amount should be provided, not both"));
    body.remove("amount");
    body.remove("precise_amount");
    body.put("amount", 1);
    body.put("destination", "bln_a");
    as(master)
        .body(body)
        .post("/transactions")
        .then()
        .statusCode(400)
        .body("errors.destination", equalTo("source and destination cannot be the same balance"));
  }

  // 03 §6, 06 §4 (ruling 6).
  @Test
  void fundsAndOverdraftFailuresUseBlnksMessages() {
    String src = balance("USD");
    String dst = balance("USD");
    Map<String, Object> body = txn(src, dst, "ref_" + UUID.randomUUID());
    body.put("amount", 10);
    as(master)
        .body(body)
        .post("/transactions")
        .then()
        .statusCode(400)
        .body("error", equalTo("insufficient funds in source balance"))
        .body("error_detail.code", equalTo("TXN_INSUFFICIENT_FUNDS"));

    body.put("overdraft_limit", 5);
    as(master)
        .body(body)
        .post("/transactions")
        .then()
        .statusCode(400)
        .body("error", equalTo("transaction exceeds overdraft limit"))
        .body("error_detail.code", equalTo("TXN_INSUFFICIENT_FUNDS"));

    // The limit applies without allow_overdraft; with no flag on, meta_data is empty and omitted.
    body.put("overdraft_limit", 10);
    as(master)
        .body(body)
        .post("/transactions")
        .then()
        .statusCode(201)
        .body("overdraft_limit", equalTo(10))
        .body("$", not(hasKey("meta_data")));
    balanceOf(src).body("balance", equalTo(-1000));
  }

  // D-1, D-15.
  @Test
  void currencyAndPrecisionMismatchesAreValidationErrors() {
    String usd = balance("USD");
    String eur = balance("EUR");
    Map<String, Object> body = txn(usd, eur, "ref_" + UUID.randomUUID());
    body.put("amount", 1);
    body.put("allow_overdraft", true);
    as(master)
        .body(body)
        .post("/transactions")
        .then()
        .statusCode(400)
        .body("error", matchesPattern("currency mismatch.*"))
        .body("error_detail.code", equalTo("TXN_VALIDATION_ERROR"));

    String other = balance("USD");
    body.put("destination", other);
    as(master).body(body).post("/transactions").then().statusCode(201);
    body.put("reference", "ref_" + UUID.randomUUID());
    body.put("precision", 1000);
    as(master)
        .body(body)
        .post("/transactions")
        .then()
        .statusCode(400)
        .body("error", matchesPattern("precision mismatch.*"))
        .body("error_detail.code", equalTo("TXN_VALIDATION_ERROR"));
  }

  // TestRecordTransaction duplicate reference (with replay off until ticket 09).
  @Test
  void aReusedReferenceIs409() {
    String src = balance("USD");
    String dst = balance("USD");
    String reference = "ref_" + UUID.randomUUID();
    Map<String, Object> body = txn(src, dst, reference);
    body.put("amount", 1);
    body.put("allow_overdraft", true);
    as(master).body(body).post("/transactions").then().statusCode(201);
    as(master)
        .body(body)
        .post("/transactions")
        .then()
        .statusCode(409)
        .body("error", equalTo("reference " + reference + " has already been used"))
        .body("error_detail.code", equalTo("TXN_DUPLICATE_REFERENCE"));
  }

  // 04 §2: a held balance lock gives 423 with Retry-After within the wait, and persists nothing.
  @Test
  void aBalanceLockedElsewhereIs423WithRetryAfterAndNothingIsPersisted() throws Exception {
    String src = balance("USD");
    String dst = balance("USD");
    String reference = "ref_" + UUID.randomUUID();
    Map<String, Object> body = txn(src, dst, reference);
    body.put("amount", 1);
    body.put("allow_overdraft", true);

    RLock held = redisson.getLock("ledger:lock:" + tenantId + ":" + dst);
    try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
      CompletableFuture.runAsync(() -> held.lock(1, TimeUnit.MINUTES), pool).get();
      long started = System.nanoTime();
      as(master)
          .body(body)
          .post("/transactions")
          .then()
          .statusCode(423)
          .header("Retry-After", "1")
          .body("error_detail.code", equalTo("GEN_RESOURCE_LOCKED"));
      assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(3));
      held.forceUnlock();
    }
    balanceOf(src).body("version", equalTo(1));
    // The same request now succeeds: the reference was never stored.
    as(master).body(body).post("/transactions").then().statusCode(201);
  }

  // Ticket 13 and 20 add these modes.
  @Test
  void queuedAndInflightRequestsAreRefusedUntilTheirTickets() {
    Map<String, Object> body = txn(balance("USD"), balance("USD"), "ref_" + UUID.randomUUID());
    body.put("amount", 1);
    body.put("skip_queue", false);
    as(master)
        .body(body)
        .post("/transactions")
        .then()
        .statusCode(400)
        .body("error_detail.code", equalTo("TXN_VALIDATION_ERROR"));
    body.put("skip_queue", true);
    body.put("inflight", true);
    as(master)
        .body(body)
        .post("/transactions")
        .then()
        .statusCode(400)
        .body("error_detail.code", equalTo("TXN_VALIDATION_ERROR"));
  }

  @Test
  void anotherTenantsBalanceIsNotFound() {
    String theirs = balanceIn(TestTenants.create(port, PLATFORM_KEY).get("master_key"));
    Map<String, Object> body = txn(theirs, balance("USD"), "ref_" + UUID.randomUUID());
    body.put("amount", 1);
    body.put("allow_overdraft", true);
    as(master)
        .body(body)
        .post("/transactions")
        .then()
        .statusCode(404)
        .body("error_detail.code", equalTo("BAL_NOT_FOUND"));
  }

  private Map<String, Object> txn(String source, String destination, String reference) {
    Map<String, Object> body = new HashMap<>();
    body.put("reference", reference);
    body.put("description", "payout");
    body.put("currency", "USD");
    body.put("precision", 100);
    body.put("source", source);
    body.put("destination", destination);
    body.put("skip_queue", true);
    return body;
  }

  private String balance(String currency) {
    return as(master)
        .body(Map.of("ledger_id", ledger, "currency", currency))
        .post("/balances")
        .then()
        .statusCode(201)
        .extract()
        .path("balance_id");
  }

  private String balanceIn(String otherMaster) {
    String otherLedger =
        as(otherMaster)
            .body(Map.of("name", "x"))
            .post("/ledgers")
            .then()
            .statusCode(201)
            .extract()
            .path("ledger_id");
    return as(otherMaster)
        .body(Map.of("ledger_id", otherLedger, "currency", "USD"))
        .post("/balances")
        .then()
        .statusCode(201)
        .extract()
        .path("balance_id");
  }

  private ValidatableResponse balanceOf(String id) {
    return as(master).get("/balances/" + id).then().statusCode(200);
  }

  private RequestSpecification as(String key) {
    return given().port(port).header("X-Blnk-Key", key).contentType(ContentType.JSON);
  }
}
