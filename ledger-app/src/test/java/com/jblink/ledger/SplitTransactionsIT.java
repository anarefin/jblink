package com.jblink.ledger;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasKey;
import static org.hamcrest.Matchers.matchesPattern;
import static org.hamcrest.Matchers.not;

import io.restassured.http.ContentType;
import io.restassured.response.ValidatableResponse;
import io.restassured.specification.RequestSpecification;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;

/**
 * Ticket 10 over HTTP against PostgreSQL and Redis: sync splits (03 §3 step 7, §5; 05 §6.1). Ports
 * the split scenarios of Jblink {@code api/transaction_api_test.go} and {@code
 * transaction_test.go}.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "ledger.security.platform-admin-key=" + SplitTransactionsIT.PLATFORM_KEY,
      "ledger.tenancy.master-key-bcrypt-cost=4",
      "ledger.transaction.lock-wait-timeout=300ms"
    })
@Import(com.jblink.ledger.testsupport.LedgerContainersConfiguration.class)
class SplitTransactionsIT {

  static final String PLATFORM_KEY = "platform-it-key-split-txns-012345";
  static final String TXN_ID = "txn_[0-9a-f-]{36}";

  @LocalServerPort int port;

  String master;
  String ledger;

  @BeforeEach
  void tenant() {
    master = TestTenants.create(port, PLATFORM_KEY).get("master_key");
    ledger =
        as(master)
            .body(Map.of("name", "ops"))
            .post("/ledgers")
            .then()
            .statusCode(201)
            .extract()
            .path("ledger_id");
  }

  // Percentage, fixed and left on the destination side: every balance moves by its leg.
  @Test
  void aDestinationSplitCreditsEachLegAndAnswersWithTheOriginal() {
    String src = balance();
    String a = balance();
    String b = balance();
    String c = balance();
    String reference = "ref_" + UUID.randomUUID();
    Map<String, Object> body = base(reference);
    body.put("amount", 1000);
    body.put("allow_overdraft", true);
    body.put("source", src);
    body.put(
        "destinations",
        List.of(
            Map.of("identifier", a, "distribution", "200"),
            Map.of("identifier", b, "distribution", "50%"),
            Map.of("identifier", c, "distribution", "left")));

    ValidatableResponse r =
        as(master)
            .body(body)
            .post("/transactions")
            .then()
            .statusCode(201)
            .body("transaction_id", matchesPattern(TXN_ID))
            .body("status", equalTo("APPLIED"))
            .body("reference", equalTo(reference))
            .body("precise_amount", equalTo(100000))
            .body("source", equalTo(src))
            .body("$", not(hasKey("destination")))
            .body("$", not(hasKey("sources")))
            .body("skip_queue", equalTo(true))
            .body("destinations[0].identifier", equalTo(a))
            .body("destinations[0].distribution", equalTo("200"))
            .body("destinations[1].distribution", equalTo("50%"))
            .body("destinations[2].distribution", equalTo("left"));
    List<String> legIds = r.extract().path("destinations.transaction_id");
    assertThat(legIds).hasSize(3).allMatch(id -> id.matches(TXN_ID)).doesNotHaveDuplicates();
    assertThat(legIds).doesNotContain(r.extract().<String>path("transaction_id"));

    balanceOf(src).body("debit_balance", equalTo(100000)).body("balance", equalTo(-100000));
    balanceOf(a).body("credit_balance", equalTo(20000)).body("balance", equalTo(20000));
    balanceOf(b).body("credit_balance", equalTo(50000)).body("balance", equalTo(50000));
    balanceOf(c).body("credit_balance", equalTo(30000)).body("balance", equalTo(30000));

    // Ticket 11 reads the legs back: each a child of the (unstored) original.
    String original = r.extract().path("transaction_id");
    as(master)
        .get("/transactions/reference/" + reference + "_1")
        .then()
        .statusCode(200)
        .body("transaction_id", equalTo(legIds.get(0)))
        .body("parent_transaction", equalTo(original))
        .body("source", equalTo(src))
        .body("destination", equalTo(a))
        .body("precise_amount", equalTo(20000))
        .body("status", equalTo("APPLIED"))
        .body("$", not(hasKey("destinations")));
    as(master).get("/transactions/" + original).then().statusCode(404);
    List<String> children =
        as(master)
            .queryParam("parent_transaction_eq", original)
            .get("/transactions")
            .then()
            .statusCode(200)
            .extract()
            .path("transaction_id");
    assertThat(children).containsExactlyInAnyOrderElementsOf(legIds);

    // Only the legs are stored: <ref>_1.._3 are taken, the bare reference is not.
    for (int n = 1; n <= 3; n++) {
      Map<String, Object> probe = single(src, a, reference + "_" + n);
      as(master).body(probe).post("/transactions").then().statusCode(409);
    }
    as(master).body(single(src, a, reference)).post("/transactions").then().statusCode(201);
  }

  // Fixed (precise_distribution), percentage and left on the source side, with an indicator.
  @Test
  void aSourceSplitDebitsEachLegIncludingAnIndicator() {
    String dst = balance();
    String a = balance();
    String indicator = "@split_" + UUID.randomUUID().toString().substring(0, 8);
    Map<String, Object> body = base("ref_" + UUID.randomUUID());
    body.put("precise_amount", 10000);
    body.put("allow_overdraft", true);
    body.put("destination", dst);
    body.put(
        "sources",
        List.of(
            Map.of("identifier", a, "precise_distribution", "1006"),
            Map.of("identifier", indicator, "distribution", "60%"),
            Map.of("identifier", "@World", "distribution", "left")));

    as(master)
        .body(body)
        .post("/transactions")
        .then()
        .statusCode(201)
        .body("status", equalTo("APPLIED"))
        .body("destination", equalTo(dst))
        .body("$", not(hasKey("source")))
        .body("sources[0].precise_distribution", equalTo("1006"))
        .body("sources[1].transaction_id", matchesPattern(TXN_ID));

    balanceOf(a).body("debit_balance", equalTo(1006));
    as(master)
        .get("/balances/indicator/" + indicator + "/currency/USD")
        .then()
        .statusCode(200)
        .body("debit_balance", equalTo(6000))
        .body("balance", equalTo(-6000));
    as(master)
        .get("/balances/indicator/@World/currency/USD")
        .then()
        .statusCode(200)
        .body("debit_balance", equalTo(2994));
    balanceOf(dst).body("credit_balance", equalTo(10000)).body("version", equalTo(4));
  }

  // 03 §4 step 11: a zero-amount leg is dropped silently; it keeps its id in the response.
  @Test
  void aZeroLegIsNotPersisted() {
    String src = balance();
    String a = balance();
    String b = balance();
    String reference = "ref_" + UUID.randomUUID();
    Map<String, Object> body = base(reference);
    body.put("precise_amount", 50);
    body.put("precision", 1);
    body.put("allow_overdraft", true);
    body.put("source", src);
    body.put(
        "destinations",
        List.of(
            Map.of("identifier", a, "distribution", "99%"),
            Map.of("identifier", b, "distribution", "1%")));
    as(master)
        .body(body)
        .post("/transactions")
        .then()
        .statusCode(201)
        .body("destinations[1].transaction_id", matchesPattern(TXN_ID));
    balanceOf(a).body("credit_balance", equalTo(50));
    balanceOf(b).body("credit_balance", equalTo(0)).body("version", equalTo(1));
    Map<String, Object> probe = single(src, a, reference + "_2");
    probe.put("precision", 1);
    as(master).body(probe).post("/transactions").then().statusCode(201);
  }

  // 03 §3.1: replay does not cover sync splits; the retry fails on the first leg's reference.
  @Test
  void aRetriedSyncSplitIs409OnTheFirstLegsReference() {
    String src = balance();
    String reference = "ref_" + UUID.randomUUID();
    Map<String, Object> body = base(reference);
    body.put("amount", 10);
    body.put("allow_overdraft", true);
    body.put("source", src);
    body.put(
        "destinations",
        List.of(
            Map.of("identifier", balance(), "distribution", "50%"),
            Map.of("identifier", balance(), "distribution", "left")));
    as(master).body(body).post("/transactions").then().statusCode(201);
    as(master)
        .body(body)
        .post("/transactions")
        .then()
        .statusCode(409)
        .body("error_detail.code", equalTo("TXN_DUPLICATE_REFERENCE"))
        .body("error", equalTo("reference " + reference + "_1 has already been used"));
    balanceOf(src).body("debit_balance", equalTo(1000));
  }

  // 03 §3.1, TE-2b: a split under a reference already stored by another request is a mismatch,
  // because the split lists are fingerprinted; nothing moves.
  @Test
  void aSplitReusingAStoredReferenceIsAnIdempotencyMismatch() {
    String src = balance();
    String a = balance();
    String reference = "ref_" + UUID.randomUUID();
    Map<String, Object> first = single(src, a, reference);
    first.put("amount", 10);
    String stored =
        as(master)
            .body(first)
            .post("/transactions")
            .then()
            .statusCode(201)
            .extract()
            .path("transaction_id");

    Map<String, Object> split = base(reference);
    split.put("amount", 10);
    split.put("allow_overdraft", true);
    split.put("source", src);
    split.put("destinations", List.of(Map.of("identifier", a, "distribution", "left")));
    as(master)
        .body(split)
        .post("/transactions")
        .then()
        .statusCode(409)
        .body("error_detail.code", equalTo("TXN_IDEMPOTENCY_MISMATCH"))
        .body("error_detail.details.transaction_id", equalTo(stored));
    balanceOf(a).body("credit_balance", equalTo(1000)).body("version", equalTo(2));
    as(master).body(single(src, a, reference + "_1")).post("/transactions").then().statusCode(201);
  }

  // A failing leg returns its own error (Jblink); earlier legs stay applied until ticket 23.
  @Test
  void aFailingLegReturnsItsError() {
    String src = balance();
    String rich = balance();
    fund(rich, 500);
    Map<String, Object> body = base("ref_" + UUID.randomUUID());
    body.put("amount", 10);
    body.put("destination", src);
    body.put(
        "sources",
        List.of(
            Map.of("identifier", rich, "distribution", "50%"),
            Map.of("identifier", balance(), "distribution", "left")));
    as(master)
        .body(body)
        .post("/transactions")
        .then()
        .statusCode(400)
        .body("error_detail.code", equalTo("TXN_INSUFFICIENT_FUNDS"));
    balanceOf(rich).body("debit_balance", equalTo(500));
  }

  // SP-2, SP-3, 05 §6.1, 06 §3.
  @ParameterizedTest(name = "{0}")
  @CsvSource(
      delimiter = '|',
      value = {
        "both split sides | {\"source\": null, \"destination\": null, \"sources\": [{\"identifier\":"
            + " \"bln_a\", \"distribution\": \"left\"}], \"destinations\": [{\"identifier\":"
            + " \"bln_b\", \"distribution\": \"left\"}]} | source | TXN_VALIDATION_ERROR",
        "source and sources | {\"sources\": [{\"identifier\": \"bln_c\", \"distribution\":"
            + " \"left\"}]} | source | TXN_VALIDATION_ERROR",
        "destination and destinations | {\"destinations\": [{\"identifier\": \"bln_c\","
            + " \"distribution\": \"left\"}]} | destination | TXN_VALIDATION_ERROR",
        "single side in the split | {\"destination\": null, \"destinations\": [{\"identifier\":"
            + " \"bln_a\", \"distribution\": \"left\"}]} | destination | TXN_VALIDATION_ERROR",
        "negative distribution | {\"destination\": null, \"destinations\": [{\"identifier\":"
            + " \"bln_c\", \"distribution\": \"-50\"}, {\"identifier\": \"bln_d\", \"distribution\":"
            + " \"left\"}]} | destinations | TXN_INVALID_DISTRIBUTION",
        "negative precise distribution | {\"destination\": null, \"destinations\":"
            + " [{\"identifier\": \"bln_c\", \"precise_distribution\": \"-5\"}]} | destinations"
            + " | TXN_INVALID_DISTRIBUTION",
      })
  void anInvalidSplitIs400WithTheLegacyErrorsKey(
      String scenario, String overrides, String field, String code) {
    Map<String, Object> body = base("ref_" + UUID.randomUUID());
    body.put("amount", 1);
    body.put("source", "bln_a");
    body.put("destination", "bln_b");
    body.putAll(io.restassured.path.json.JsonPath.from(overrides).getMap("$"));
    as(master)
        .body(body)
        .post("/transactions")
        .then()
        .statusCode(400)
        .body("errors", hasKey(field))
        .body("error_detail.code", equalTo(code));
  }

  // 03 §5 steps 5 and 8, 06 §3: refused by the allocation, before anything moves.
  @ParameterizedTest(name = "{0}")
  @CsvSource(
      delimiter = '|',
      value = {
        "over 100 percent | 60% | 50% | total distributions exceed 100% or total amount",
        "fixed over the total | 800 | 300 | fixed amount exceeds remaining transaction amount",
        "two lefts | left | left | multiple identifiers with 'left' distribution",
      })
  void anImpossibleAllocationIs400InvalidDistribution(
      String scenario, String first, String second, String message) {
    String src = balance();
    Map<String, Object> body = base("ref_" + UUID.randomUUID());
    body.put("amount", 1000);
    body.put("allow_overdraft", true);
    body.put("source", src);
    body.put(
        "destinations",
        List.of(
            Map.of("identifier", balance(), "distribution", first),
            Map.of("identifier", balance(), "distribution", second)));
    as(master)
        .body(body)
        .post("/transactions")
        .then()
        .statusCode(400)
        .body("error", equalTo(message))
        .body("error_detail.code", equalTo("TXN_INVALID_DISTRIBUTION"));
    balanceOf(src).body("version", equalTo(1));
  }

  private void fund(String balance, long minor) {
    Map<String, Object> body = single("@World", balance, "ref_" + UUID.randomUUID());
    body.remove("amount");
    body.put("precise_amount", minor);
    as(master).body(body).post("/transactions").then().statusCode(201);
  }

  private Map<String, Object> base(String reference) {
    Map<String, Object> body = new HashMap<>();
    body.put("reference", reference);
    body.put("description", "split");
    body.put("currency", "USD");
    body.put("precision", 100);
    body.put("skip_queue", true);
    return body;
  }

  private Map<String, Object> single(String source, String destination, String reference) {
    Map<String, Object> body = base(reference);
    body.put("amount", 1);
    body.put("allow_overdraft", true);
    body.put("source", source);
    body.put("destination", destination);
    return body;
  }

  private String balance() {
    return as(master)
        .body(Map.of("ledger_id", ledger, "currency", "USD"))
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
    return given().port(port).header("X-Jblink-Key", key).contentType(ContentType.JSON);
  }
}
