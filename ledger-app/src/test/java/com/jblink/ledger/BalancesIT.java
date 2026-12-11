package com.jblink.ledger;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.everyItem;
import static org.hamcrest.Matchers.hasKey;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.matchesPattern;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.notNullValue;

import com.jblink.ledger.testsupport.LedgerContainers;
import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.restassured.http.ContentType;
import io.restassured.response.ValidatableResponse;
import io.restassured.specification.RequestSpecification;
import java.math.BigInteger;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;

/**
 * Ticket 07 over HTTP against PostgreSQL (05 §3, §13; 01 §3.2; D-10, D-15; API-4, API-5; 09 §2).
 * Ports Jblink {@code api/balance_api_test.go}, {@code balance_test.go} and {@code
 * database/balance_test.go} (10 §4).
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "ledger.security.platform-admin-key=" + BalancesIT.PLATFORM_KEY,
      "ledger.tenancy.master-key-bcrypt-cost=4"
    })
@Import(LedgerContainersConfiguration.class)
class BalancesIT {

  static final String PLATFORM_KEY = "platform-it-key-balances-0123";
  static final String UUID_V7 =
      "[0-9a-f]{8}-[0-9a-f]{4}-7[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}";
  static final String GL = "general_ledger_id";

  @LocalServerPort int port;
  @Autowired MeterRegistry meters;

  String master;
  String ledger;

  @BeforeEach
  void tenant() {
    master = newTenant();
    ledger = newLedger(master);
  }

  // api TestCreateBalance: Valid Balance; balance_test TestCreateBalance; database
  // TestCreateBalance_Success
  @Test
  void createReturns201WithAnEmptyVersionOneBalance() {
    Instant before = Instant.now().minusSeconds(5);
    ValidatableResponse created =
        create(Map.of("ledger_id", ledger, "currency", "USD", "meta_data", Map.of("k", "v")))
            .statusCode(201)
            .body("balance_id", matchesPattern("bln_" + UUID_V7))
            .body("ledger_id", equalTo(ledger))
            .body("currency", equalTo("USD"))
            .body("balance", equalTo(0))
            .body("credit_balance", equalTo(0))
            .body("debit_balance", equalTo(0))
            .body("inflight_balance", equalTo(0))
            .body("inflight_credit_balance", equalTo(0))
            .body("inflight_debit_balance", equalTo(0))
            .body("version", equalTo(1))
            .body("identity_id", equalTo(""))
            .body("track_fund_lineage", equalTo(false))
            .body("allocation_strategy", equalTo("FIFO"))
            .body("meta_data.k", equalTo("v"))
            .body("created_at", matchesPattern(".*Z"));
    assertThat(Instant.parse(created.extract().<String>path("created_at"))).isAfter(before);
  }

  // 05 §3, API-5: omitempty fields of Jblink model.Balance.
  @Test
  void theResponseOmitsOnlyJblinksOmitemptyFields() {
    create(Map.of("ledger_id", ledger, "currency", "USD"))
        .statusCode(201)
        .body("$", not(hasKey("indicator")))
        .body("$", not(hasKey("ledger")))
        .body("$", not(hasKey("identity")))
        .body("$", not(hasKey("queued_debit_balance")))
        .body("$", not(hasKey("queued_credit_balance")))
        .body("$", not(hasKey("precision")))
        .body("$", hasKey("identity_id"))
        .body("$", not(hasKey("inflight_expires_at")))
        .body("meta_data", equalTo(Map.of()));
  }

  // API-4: integer amounts are JSON numbers, exact beyond 64 bits.
  @Test
  void amountsAreExactJsonNumbers() throws SQLException {
    String id = createdId(Map.of("ledger_id", ledger, "currency", "USD"));
    BigInteger huge = new BigInteger("123456789012345678901234567890");
    superuser(
        "UPDATE ledger.balances SET credit_balance = ?::numeric, balance = ?::numeric"
            + " WHERE balance_id = ?",
        huge.toString(),
        huge.toString(),
        id);

    String body = as(master).get("/balances/" + id).then().statusCode(200).extract().asString();
    assertThat(body).contains("\"balance\":" + huge).contains("\"credit_balance\":" + huge);
  }

  // api TestCreateBalance: Missing Ledger ID / Missing Currency
  @Test
  void aMissingLedgerOrCurrencyIs400WithTheLegacyErrorsKey() {
    create(Map.of("currency", "USD"))
        .statusCode(400)
        .body("errors.ledger_id", notNullValue())
        .body("$", not(hasKey("error")))
        .body("error_detail.code", equalTo("BAL_VALIDATION_ERROR"));
    create(Map.of("ledger_id", ledger))
        .statusCode(400)
        .body("errors.currency", notNullValue())
        .body("error_detail.code", equalTo("BAL_VALIDATION_ERROR"));
  }

  // database CreateBalance foreign_key_violation -> "Invalid ledger ID"
  @Test
  void anUnknownLedgerIsRejectedAsJblinkDoes() {
    create(Map.of("ledger_id", "ldg_missing", "currency", "USD"))
        .statusCode(400)
        .body("error_detail.code", equalTo("GEN_BAD_REQUEST"))
        .body("error", equalTo("Invalid ledger ID"));
    // Another tenant's ledger is just as unknown.
    String other = newLedger(newTenant());
    create(Map.of("ledger_id", other, "currency", "USD"))
        .statusCode(400)
        .body("error_detail.code", equalTo("GEN_BAD_REQUEST"));
  }

  // D-15, ADR 0003, AM-2
  @Test
  void aPositiveIntegerPrecisionIsFixedAndZeroOrOmittedLeavesItUnset() {
    String fixed =
        create(Map.of("ledger_id", ledger, "currency", "USD", "precision", 100))
            .statusCode(201)
            .body("precision", equalTo(100))
            .extract()
            .path("balance_id");
    as(master).get("/balances/" + fixed).then().body("precision", equalTo(100));

    create(Map.of("ledger_id", ledger, "currency", "USD", "precision", 0))
        .statusCode(201)
        .body("$", not(hasKey("precision")));
    create(Map.of("ledger_id", ledger, "currency", "USD", "precision", 1000.0))
        .statusCode(201)
        .body("precision", equalTo(1000));

    for (Object bad : List.of(-1, 2.5, -100.5)) {
      create(Map.of("ledger_id", ledger, "currency", "USD", "precision", bad))
          .statusCode(400)
          .body("error_detail.code", equalTo("BAL_VALIDATION_ERROR"))
          .body("errors.precision", notNullValue());
    }
  }

  // api TestCreateBalance_WithIndicator (all cases); database
  // TestCreateBalance_DuplicateIndicatorCurrency
  @Test
  void indicatorsLiveOnlyInTheGeneralLedgerUniquePerTenantAndCurrency() {
    String indicator = "@" + UUID.randomUUID();
    create(Map.of("ledger_id", GL, "currency", "USD", "indicator", indicator))
        .statusCode(201)
        .body("indicator", equalTo(indicator))
        .body("ledger_id", equalTo(GL));

    for (Map<String, Object> bad :
        List.<Map<String, Object>>of(
            Map.of("ledger_id", GL, "currency", "USD", "indicator", "no-at-prefix"),
            Map.of("ledger_id", GL, "currency", "USD", "indicator", "@cash flow"),
            Map.of("ledger_id", GL, "currency", "USD", "indicator", "@"),
            Map.of("ledger_id", ledger, "currency", "USD", "indicator", "@cash"))) {
      create(bad)
          .statusCode(400)
          .body("error_detail.code", equalTo("BAL_VALIDATION_ERROR"))
          .body("errors.indicator", notNullValue());
    }

    create(Map.of("ledger_id", GL, "currency", "USD", "indicator", indicator))
        .statusCode(409)
        .body("error_detail.code", equalTo("GEN_CONFLICT"));
    create(Map.of("ledger_id", GL, "currency", "EUR", "indicator", indicator)).statusCode(201);
    // D-10: another tenant may use the same indicator and currency.
    as(newTenant())
        .contentType(ContentType.JSON)
        .body(Map.of("ledger_id", GL, "currency", "USD", "indicator", indicator))
        .post("/balances")
        .then()
        .statusCode(201);
  }

  @Test
  void surroundingWhitespaceIsTrimmedFromTheIndicator() {
    create(Map.of("ledger_id", GL, "currency", "USD", "indicator", "  @trimmed  "))
        .statusCode(201)
        .body("indicator", equalTo("@trimmed"));
  }

  // 01 §3.2: allocation_strategy and track_fund_lineage
  @Test
  void allocationStrategyIsUppercasedAndLineageNeedsAnIdentity() {
    create(Map.of("ledger_id", ledger, "currency", "USD", "allocation_strategy", " lifo "))
        .statusCode(201)
        .body("allocation_strategy", equalTo("LIFO"));
    create(Map.of("ledger_id", ledger, "currency", "USD", "allocation_strategy", "Proportional"))
        .statusCode(201)
        .body("allocation_strategy", equalTo("PROPORTIONAL"));
    create(Map.of("ledger_id", ledger, "currency", "USD", "allocation_strategy", "random"))
        .statusCode(400)
        .body("error_detail.code", equalTo("BAL_VALIDATION_ERROR"))
        .body("errors.allocation_strategy", notNullValue());

    String identity =
        as(master)
            .contentType(ContentType.JSON)
            .body(Map.of("first_name", "Lineage"))
            .post("/identities")
            .then()
            .statusCode(201)
            .extract()
            .path("identity_id");
    create(Map.of("ledger_id", ledger, "currency", "USD", "track_fund_lineage", true))
        .statusCode(400)
        .body("error_detail.code", equalTo("BAL_VALIDATION_ERROR"))
        .body("errors.identity_id", notNullValue());
    create(
            Map.of(
                "ledger_id",
                ledger,
                "currency",
                "USD",
                "track_fund_lineage",
                true,
                "identity_id",
                identity))
        .statusCode(201)
        .body("track_fund_lineage", equalTo(true))
        .body("identity_id", equalTo(identity));
    // Ticket 29: an identity the tenant does not have is refused like an unknown ledger.
    create(Map.of("ledger_id", ledger, "currency", "EUR", "identity_id", "idt_123"))
        .statusCode(400)
        .body("error_detail.code", equalTo("GEN_BAD_REQUEST"));
  }

  // api TestGetBalance, TestGetBalanceWithIncludes; database TestGetBalanceByID_Success/_NotFound
  @Test
  void getReturnsTheBalanceEmbeddingTheLedgerOnRequestOr404() {
    String id = createdId(Map.of("ledger_id", ledger, "currency", "NGN"));

    as(master)
        .get("/balances/" + id)
        .then()
        .statusCode(200)
        .body("balance_id", equalTo(id))
        .body("currency", equalTo("NGN"))
        .body("$", not(hasKey("ledger")));
    as(master)
        .queryParam("include[]", "ledger")
        .get("/balances/" + id)
        .then()
        .statusCode(200)
        .body("ledger.ledger_id", equalTo(ledger))
        .body("ledger.name", equalTo("balances-ledger"));
    as(master)
        .queryParam("include", "ledger")
        .get("/balances/" + id)
        .then()
        .body("ledger.ledger_id", equalTo(ledger));

    assertError(as(master).get("/balances/bln_missing").then(), 404, "BAL_NOT_FOUND");
    // RLS: another tenant's balance does not exist for this one.
    assertError(as(newTenant()).get("/balances/" + id).then(), 404, "BAL_NOT_FOUND");
  }

  // Ticket 16 (05 §3, 03 §9): api TestGetBalanceByID_WithQueuedTransactions*, _Without...: only
  // with_queued=true adds the pending queued sums, computed on read. The worker is off here, so
  // the queued rows stay pending.
  @Test
  void withQueuedAddsThePendingQueuedSums() {
    String id = createdId(Map.of("ledger_id", ledger, "currency", "USD"));
    String other = createdId(Map.of("ledger_id", ledger, "currency", "USD"));
    queue(id, other, 12.5);
    queue(id, other, 0.5);
    queue(other, id, 3);

    as(master)
        .queryParam("with_queued", "true")
        .get("/balances/" + id)
        .then()
        .statusCode(200)
        .body("queued_debit_balance", equalTo(1300))
        .body("queued_credit_balance", equalTo(300))
        .body("balance", equalTo(0));
    as(master)
        .get("/balances/" + id)
        .then()
        .statusCode(200)
        .body("$", not(hasKey("queued_debit_balance")))
        .body("$", not(hasKey("queued_credit_balance")));
    as(master)
        .queryParam("with_queued", "false")
        .get("/balances/" + id)
        .then()
        .body("$", not(hasKey("queued_debit_balance")));
    String empty = createdId(Map.of("ledger_id", ledger, "currency", "USD"));
    as(master)
        .queryParam("with_queued", "true")
        .get("/balances/" + empty)
        .then()
        .body("queued_debit_balance", equalTo(0))
        .body("queued_credit_balance", equalTo(0));
    assertError(
        as(master).queryParam("with_queued", "true").get("/balances/bln_missing").then(),
        404,
        "BAL_NOT_FOUND");
  }

  private void queue(String source, String destination, double amount) {
    as(master)
        .contentType(ContentType.JSON)
        .body(
            Map.of(
                "amount",
                amount,
                "precision",
                100,
                "currency",
                "USD",
                "reference",
                "ref_" + UUID.randomUUID(),
                "description",
                "queued",
                "source",
                source,
                "destination",
                destination))
        .post("/transactions")
        .then()
        .statusCode(201)
        .body("status", equalTo("QUEUED"));
  }

  // api TestGetBalanceByIndicator; balance_test TestGetBalanceByIndicator; database
  // TestGetBalanceByIndicator_Success/_NotFound
  @Test
  void getByIndicatorAndCurrencyFindsTheGeneralLedgerBalance() {
    String id = createdId(Map.of("ledger_id", GL, "currency", "USD", "indicator", "@World"));

    as(master)
        .get("/balances/indicator/@World/currency/USD")
        .then()
        .statusCode(200)
        .body("balance_id", equalTo(id))
        .body("indicator", equalTo("@World"))
        .body("ledger_id", equalTo(GL));
    as(master)
        .urlEncodingEnabled(false)
        .get("/balances/indicator/%40World/currency/USD")
        .then()
        .statusCode(200)
        .body("balance_id", equalTo(id));

    assertError(
        as(master).get("/balances/indicator/@World/currency/EUR").then(), 404, "BAL_NOT_FOUND");
    assertError(
        as(master).get("/balances/indicator/@Nobody/currency/USD").then(), 404, "BAL_NOT_FOUND");
    assertError(
        as(newTenant()).get("/balances/indicator/@World/currency/USD").then(),
        404,
        "BAL_NOT_FOUND");
  }

  // api TestGetBalances; balance_test TestGetAllBalances; database TestGetAllBalances_Success
  @Test
  void listPagesByTenWithQueryFilters() {
    for (int i = 0; i < 12; i++) {
      create(Map.of("ledger_id", ledger, "currency", i % 2 == 0 ? "USD" : "EUR")).statusCode(201);
    }

    as(master).get("/balances").then().statusCode(200).body("$", hasSize(10));
    as(master).queryParam("limit", 50).get("/balances").then().body("$", hasSize(12));
    as(master)
        .queryParam("currency_eq", "EUR")
        .queryParam("limit", 50)
        .get("/balances")
        .then()
        .statusCode(200)
        .body("$", hasSize(6))
        .body("currency", everyItem(equalTo("EUR")));
    as(master)
        .queryParam("ledger_id_eq", GL)
        .get("/balances")
        .then()
        .statusCode(200)
        .body("$", hasSize(0));
  }

  // database TestGetAllBalances_Empty
  @Test
  void aFreshTenantListsNoBalances() {
    as(master).get("/balances").then().statusCode(200).body("$", hasSize(0));
  }

  // api TestFilterBalances (all cases); 05 §13 numeric comparisons on amount columns
  @Test
  void filterAppliesTheBalanceWhitelistWithNumericAmountComparisons() throws SQLException {
    String rich = createdId(Map.of("ledger_id", ledger, "currency", "USD"));
    String poor = createdId(Map.of("ledger_id", ledger, "currency", "USD"));
    createdId(Map.of("ledger_id", ledger, "currency", "GBP", "meta_data", Map.of("tier", "gold")));
    superuser(
        "UPDATE ledger.balances SET credit_balance = 1000, balance = 1000 WHERE balance_id = ?",
        rich);
    superuser(
        "UPDATE ledger.balances SET credit_balance = 90, balance = 90 WHERE balance_id = ?", poor);

    filter(Map.of("filters", List.of(filt("currency", "eq", "USD", null))))
        .statusCode(200)
        .body("$", hasSize(2));
    filter(Map.of("filters", List.of(filt("currency", "in", null, List.of("GBP", "ZZZ")))))
        .statusCode(200)
        .body("currency", contains("GBP"));
    filter(Map.of("filters", List.of(filt("currency", "eq", "USD", null)), "include_count", true))
        .statusCode(200)
        .body("total_count", equalTo(2))
        .body("data", hasSize(2));
    filter(Map.of("filters", List.of(filt("balance", "gt", 100, null))))
        .statusCode(200)
        .body("balance_id", contains(rich));
    filter(Map.of("filters", List.of(filt("credit_balance", "between", null, List.of(50, 500)))))
        .statusCode(200)
        .body("balance_id", contains(poor));
    filter(
            Map.of(
                "filters",
                List.of(filt("inflight_balance", "eq", 0, null)),
                "sort_by",
                "balance",
                "sort_order",
                "asc"))
        .statusCode(200)
        .body("balance", contains(0, 90, 1000));
    filter(Map.of("filters", List.of(filt("meta_data.tier", "eq", "gold", null))))
        .statusCode(200)
        .body("currency", contains("GBP"));
    filter(Map.of("filters", List.of(filt("ledger_id", "eq", ledger, null))))
        .statusCode(200)
        .body("balance_id", containsInAnyOrder(notNullValue(), notNullValue(), notNullValue()));
    as(master)
        .queryParam("balance_gte", 90)
        .queryParam("currency_eq", "USD")
        .get("/balances")
        .then()
        .statusCode(200)
        .body("balance_id", containsInAnyOrder(rich, poor));

    // Malformed JSON body; Invalid filter operator; a field outside the whitelist.
    as(master)
        .contentType(ContentType.JSON)
        .body("{not json")
        .post("/balances/filter")
        .then()
        .statusCode(400);
    assertError(
        filter(Map.of("filters", List.of(filt("currency", "badop", "x", null)))),
        400,
        "GEN_VALIDATION_ERROR");
    for (String field : List.of("version", "precision", "tenant_id", "name")) {
      assertError(
          filter(Map.of("filters", List.of(filt(field, "eq", "1", null)))),
          400,
          "GEN_VALIDATION_ERROR");
    }
  }

  @Test
  void generalLedgerFiltersUseThePublicId() {
    createdId(Map.of("ledger_id", GL, "currency", "USD", "indicator", "@World"));
    createdId(Map.of("ledger_id", ledger, "currency", "USD"));

    filter(Map.of("filters", List.of(filt("ledger_id", "eq", GL, null))))
        .statusCode(200)
        .body("indicator", contains("@World"))
        .body("ledger_id", contains(GL));
  }

  // 09 §2
  @Test
  void everyCreatedBalanceIsCounted() {
    double before = createdTotal();
    createdId(Map.of("ledger_id", ledger, "currency", "USD"));
    createdId(Map.of("ledger_id", ledger, "currency", "EUR"));
    create(Map.of("ledger_id", "ldg_missing", "currency", "USD")).statusCode(400);

    assertThat(createdTotal() - before).isEqualTo(2.0);
  }

  @Test
  void currencyIsNotAnUpdatableField() throws SQLException {
    String id = createdId(Map.of("ledger_id", ledger, "currency", "USD"));
    org.assertj.core.api.Assertions.assertThatThrownBy(
            () -> superuser("UPDATE ledger.balances SET currency = 'EUR' WHERE balance_id = ?", id))
        .hasMessageContaining("currency");
    as(master).get("/balances/" + id).then().body("currency", equalTo("USD"));
  }

  // api TestUpdateBalanceIdentity (05 §3, item 19): valid update, missing identity_id, invalid
  // JSON, unknown identity, unknown balance.
  @Test
  void putIdentityLinksTheBalanceToAnIdentity() {
    String balance = createdId(Map.of("ledger_id", ledger, "currency", "USD"));
    String identity = newIdentity(master);

    json(master)
        .body(Map.of("identity_id", identity))
        .put("/balances/" + balance + "/identity")
        .then()
        .statusCode(200)
        .body("message", equalTo("Balance identity updated successfully"));
    as(master).get("/balances/" + balance).then().body("identity_id", equalTo(identity));

    assertError(
        json(master).body(Map.of()).put("/balances/" + balance + "/identity").then(),
        400,
        "GEN_VALIDATION_ERROR");
    assertError(
        json(master)
            .body(Map.of("identity_id", " "))
            .put("/balances/" + balance + "/identity")
            .then(),
        400,
        "GEN_VALIDATION_ERROR");
    assertError(
        json(master).body("{bad").put("/balances/" + balance + "/identity").then(),
        400,
        "GEN_MALFORMED_REQUEST");
    assertError(
        json(master)
            .body(Map.of("identity_id", "idt_nonexistent"))
            .put("/balances/" + balance + "/identity")
            .then(),
        404,
        "IDT_NOT_FOUND");
    assertError(
        json(master)
            .body(Map.of("identity_id", identity))
            .put("/balances/bln_nonexistent/identity")
            .then(),
        404,
        "BAL_NOT_FOUND");
  }

  // 07 §3 and the item 15 ruling: another tenant's identity is unknown, and an API key needs
  // balances:write plus identities:read to link one.
  @Test
  void putIdentityIsTenantScopedAndNeedsIdentitiesRead() {
    String balance = createdId(Map.of("ledger_id", ledger, "currency", "USD"));
    String foreign = newIdentity(newTenant());
    assertError(
        json(master)
            .body(Map.of("identity_id", foreign))
            .put("/balances/" + balance + "/identity")
            .then(),
        404,
        "IDT_NOT_FOUND");

    String identity = newIdentity(master);
    assertError(
        json(apiKey(List.of("balances:write")))
            .body(Map.of("identity_id", identity))
            .put("/balances/" + balance + "/identity")
            .then(),
        403,
        "AUTH_INSUFFICIENT_PERMISSIONS");
    assertError(
        json(apiKey(List.of("identities:read", "balances:read")))
            .body(Map.of("identity_id", identity))
            .put("/balances/" + balance + "/identity")
            .then(),
        403,
        "AUTH_INSUFFICIENT_PERMISSIONS");
    as(master).get("/balances/" + balance).then().body("identity_id", equalTo(""));
    json(apiKey(List.of("balances:write", "identities:read")))
        .body(Map.of("identity_id", identity))
        .put("/balances/" + balance + "/identity")
        .then()
        .statusCode(200);
  }

  private String newIdentity(String key) {
    return json(key)
        .body(Map.of("first_name", "Ada", "last_name", "Obi"))
        .post("/identities")
        .then()
        .statusCode(201)
        .extract()
        .path("identity_id");
  }

  private String apiKey(List<String> scopes) {
    return json(master)
        .body(
            Map.of(
                "name",
                "balances-it",
                "owner",
                "owner_balances",
                "scopes",
                scopes,
                "expires_at",
                Instant.now().plusSeconds(86_400).toString()))
        .post("/api-keys")
        .then()
        .statusCode(201)
        .extract()
        .path("key");
  }

  private RequestSpecification json(String key) {
    return as(key).contentType(ContentType.JSON);
  }

  private double createdTotal() {
    return meters.find("ledger.balance.created.total").counters().stream()
        .mapToDouble(Counter::count)
        .sum();
  }

  private String newTenant() {
    return given()
        .port(port)
        .header("X-Platform-Key", PLATFORM_KEY)
        .contentType(ContentType.JSON)
        .body(Map.of("name", "balances-" + UUID.randomUUID()))
        .post("/admin/tenants")
        .then()
        .statusCode(201)
        .extract()
        .path("master_key");
  }

  private String newLedger(String key) {
    return as(key)
        .contentType(ContentType.JSON)
        .body(Map.of("name", "balances-ledger"))
        .post("/ledgers")
        .then()
        .statusCode(201)
        .extract()
        .path("ledger_id");
  }

  private ValidatableResponse create(Map<String, Object> body) {
    return as(master).contentType(ContentType.JSON).body(body).post("/balances").then();
  }

  private String createdId(Map<String, Object> body) {
    return create(body).statusCode(201).extract().path("balance_id");
  }

  private ValidatableResponse filter(Map<String, Object> body) {
    return as(master).contentType(ContentType.JSON).body(body).post("/balances/filter").then();
  }

  private static Map<String, Object> filt(
      String field, String operator, @Nullable Object value, @Nullable List<?> values) {
    Map<String, Object> f = new HashMap<>();
    f.put("field", field);
    f.put("operator", operator);
    if (value != null) {
      f.put("value", value);
    }
    if (values != null) {
      f.put("values", values);
    }
    return f;
  }

  private RequestSpecification as(String key) {
    return given().port(port).header("X-Jblink-Key", key);
  }

  private static void superuser(String sql, String... args) throws SQLException {
    try (Connection c = LedgerContainers.superuserConnection();
        PreparedStatement ps = c.prepareStatement(sql)) {
      for (int i = 0; i < args.length; i++) {
        ps.setString(i + 1, args[i]);
      }
      ps.executeUpdate();
    }
  }

  private static void assertError(ValidatableResponse response, int status, String code) {
    response
        .statusCode(status)
        .contentType(ContentType.JSON)
        .body("error_detail.code", equalTo(code));
  }
}
