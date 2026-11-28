package com.jblink.ledger;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasKey;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.matchesPattern;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import io.restassured.http.ContentType;
import io.restassured.response.ValidatableResponse;
import io.restassured.specification.RequestSpecification;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Ticket 30 over HTTP (05 §8, §13; 06 §1; 08 §8; D-7, D-10), with the generator on WireMock. Ports
 * Jblink {@code api/accounts_test.go} (scenario names in the comments) and checks the response
 * against Jblink's {@code model.Account} contract: the same keys in the same order, {@code ledger},
 * {@code balance} and {@code identity} present as {@code null} unless included.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "ledger.security.platform-admin-key=" + AccountsIT.PLATFORM_KEY,
      "ledger.tenancy.master-key-bcrypt-cost=4",
      "ledger.account-number-generation.enable-auto-generation=true",
      "ledger.account-number-generation.http-service.timeout=1s",
      "ledger.account-number-generation.http-service.headers.Authorization=Bearer gen-token",
      "logging.level.com.jblink=DEBUG"
    })
@Import(LedgerContainersConfiguration.class)
@ExtendWith(OutputCaptureExtension.class)
class AccountsIT {

  static final String PLATFORM_KEY = "platform-it-key-accounts-0001";
  static final String UUID_V7 =
      "[0-9a-f]{8}-[0-9a-f]{4}-7[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}";

  /** Jblink {@code model.Account} JSON keys, in order. */
  static final List<String> JBLINK_ACCOUNT_KEYS =
      List.of(
          "account_id",
          "name",
          "number",
          "bank_name",
          "currency",
          "balance_id",
          "identity_id",
          "ledger_id",
          "ledger",
          "balance",
          "identity",
          "created_at",
          "meta_data");

  static final WireMockServer GENERATOR = new WireMockServer(options().dynamicPort());

  static {
    GENERATOR.start();
  }

  @DynamicPropertySource
  static void generator(DynamicPropertyRegistry registry) {
    registry.add(
        "ledger.account-number-generation.http-service.url",
        () -> GENERATOR.url("/generateAccount"));
  }

  @AfterAll
  static void stopGenerator() {
    GENERATOR.stop();
  }

  @LocalServerPort int port;

  String master;
  String ledger;
  String person;
  String organisation;

  @BeforeEach
  void tenant() {
    GENERATOR.resetAll();
    master = TestTenants.create(port, PLATFORM_KEY).get("master_key");
    ledger = created("/ledgers", Map.of("name", "main"), "ledger_id");
    person =
        created("/identities", Map.of("first_name", "Ann", "last_name", "Bello"), "identity_id");
    organisation =
        created(
            "/identities",
            Map.of("identity_type", "organization", "organization_name", "Acme Ltd"),
            "identity_id");
  }

  // api TestGetAccount, TestGetAccountWithIncludes; contract against Jblink model.Account
  @Test
  void anAccountOnAnExistingBalanceAnswers201InJblinksShapeAndEmbedsOnRequest() {
    String balance =
        created(
            "/balances",
            Map.of("ledger_id", ledger, "currency", "USD", "identity_id", organisation),
            "balance_id");

    String body =
        json(master)
            .body(
                Map.of(
                    "balance_id",
                    balance,
                    "bank_name",
                    "Test Bank",
                    "number",
                    "1000000001",
                    "meta_data",
                    Map.of("tier", "gold")))
            .post("/accounts")
            .then()
            .statusCode(201)
            .body("account_id", matchesPattern("acc_" + UUID_V7))
            .body("name", org.hamcrest.Matchers.equalTo("Acme Ltd"))
            .body("ledger_id", org.hamcrest.Matchers.equalTo(ledger))
            .body("identity_id", org.hamcrest.Matchers.equalTo(organisation))
            .body("currency", org.hamcrest.Matchers.equalTo("USD"))
            .body("balance_id", org.hamcrest.Matchers.equalTo(balance))
            .body("created_at", matchesPattern(".*Z"))
            .body("meta_data.tier", org.hamcrest.Matchers.equalTo("gold"))
            .body("ledger", nullValue())
            .extract()
            .asString();
    assertThat(keys(body)).containsExactlyElementsOf(JBLINK_ACCOUNT_KEYS);
    String id = io.restassured.path.json.JsonPath.from(body).getString("account_id");

    as(master)
        .get("/accounts/" + id)
        .then()
        .statusCode(200)
        .body("account_id", org.hamcrest.Matchers.equalTo(id))
        .body("balance", nullValue())
        .body("identity", nullValue());
    as(master)
        .get("/accounts/" + id + "?include=balance")
        .then()
        .statusCode(200)
        .body("balance.balance_id", org.hamcrest.Matchers.equalTo(balance))
        .body("balance.balance", org.hamcrest.Matchers.equalTo(0))
        .body("identity", nullValue())
        .body("created_at", notNullValue());
    as(master)
        .get("/accounts/" + id + "?include=identity")
        .then()
        .body("identity.identity_id", org.hamcrest.Matchers.equalTo(organisation))
        .body("identity.organization_name", org.hamcrest.Matchers.equalTo("Acme Ltd"));
    as(master)
        .get("/accounts/" + id + "?include=balance,identity,ledger")
        .then()
        .body("balance.balance_id", org.hamcrest.Matchers.equalTo(balance))
        .body("identity.identity_id", org.hamcrest.Matchers.equalTo(organisation))
        .body("ledger.ledger_id", org.hamcrest.Matchers.equalTo(ledger));
    as(master)
        .get("/accounts/" + id + "?include=ledger&include=identity")
        .then()
        .body("ledger.name", org.hamcrest.Matchers.equalTo("main"))
        .body("identity", notNullValue())
        .body("balance", nullValue());
  }

  // D-7: without a balance_id the account gets a new balance; the name comes from the identity.
  @Test
  void withoutABalanceIdANewBalanceIsCreatedForTheAccount() {
    String balance =
        json(master)
            .body(
                Map.of(
                    "ledger_id",
                    ledger,
                    "identity_id",
                    person,
                    "currency",
                    "NGN",
                    "number",
                    "2000000001",
                    "bank_name",
                    "Test Bank"))
            .post("/accounts")
            .then()
            .statusCode(201)
            .body("name", org.hamcrest.Matchers.equalTo("Ann Bello"))
            .body("balance_id", matchesPattern("bln_" + UUID_V7))
            .extract()
            .path("balance_id");

    as(master)
        .get("/balances/" + balance)
        .then()
        .statusCode(200)
        .body("currency", org.hamcrest.Matchers.equalTo("NGN"))
        .body("identity_id", org.hamcrest.Matchers.equalTo(person))
        .body("ledger_id", org.hamcrest.Matchers.equalTo(ledger));
  }

  // api TestCreateAccount: "Missing required fields", "Both BalanceId and LedgerId provided"
  @Test
  void invalidRequestsAre400WithTheLegacyErrorsKey() {
    legacyError(
            json(master)
                .body(Map.of("bank_name", "Test Bank", "number", "1"))
                .post("/accounts")
                .then())
        .body("errors", hasKey("ledger_id"))
        .body("errors", hasKey("identity_id"))
        .body("errors", hasKey("currency"));
    legacyError(
            json(master)
                .body(
                    Map.of(
                        "bank_name",
                        "Test Bank",
                        "number",
                        "1",
                        "balance_id",
                        "bln_1",
                        "ledger_id",
                        "ldg_1"))
                .post("/accounts")
                .then())
        .body(
            "errors.ledger_id",
            org.hamcrest.Matchers.equalTo(
                "either LedgerId or BalanceId must be provided, not both"));
    assertError(json(master).body("{").post("/accounts").then(), 400, "GEN_MALFORMED_REQUEST");
  }

  @Test
  void unknownBalancesIdentitiesAndLedgersGiveTheirNotFoundCodes() {
    assertError(
        json(master)
            .body(Map.of("balance_id", "bln_missing", "number", "1", "bank_name", "b"))
            .post("/accounts")
            .then(),
        404,
        "BAL_NOT_FOUND");
    assertError(
        json(master).body(fresh("idt_missing", "3")).post("/accounts").then(),
        404,
        "IDT_NOT_FOUND");
    Map<String, Object> badLedger = new HashMap<>(fresh(person, "3"));
    badLedger.put("ledger_id", "ldg_missing");
    assertError(json(master).body(badLedger).post("/accounts").then(), 404, "LGR_NOT_FOUND");
  }

  // D-10
  @Test
  void aNumberIsUniqueInTheTenantOnly() {
    json(master).body(fresh(person, "4000000001")).post("/accounts").then().statusCode(201);
    assertError(
        json(master).body(fresh(person, "4000000001")).post("/accounts").then(),
        409,
        "ACC_DUPLICATE");

    String other = TestTenants.create(port, PLATFORM_KEY).get("master_key");
    String otherLedger =
        json(other).body(Map.of("name", "l")).post("/ledgers").then().extract().path("ledger_id");
    String otherPerson =
        json(other)
            .body(Map.of("first_name", "Bo"))
            .post("/identities")
            .then()
            .extract()
            .path("identity_id");
    json(other)
        .body(
            Map.of(
                "ledger_id", otherLedger,
                "identity_id", otherPerson,
                "currency", "USD",
                "number", "4000000001",
                "bank_name", "b"))
        .post("/accounts")
        .then()
        .statusCode(201);
  }

  // 07 §2, 10 §6: RLS isolation of accounts end to end.
  @Test
  void anotherTenantCannotSeeTheAccount() {
    String id =
        json(master)
            .body(fresh(person, "5000000001"))
            .post("/accounts")
            .then()
            .extract()
            .path("account_id");
    String other = TestTenants.create(port, PLATFORM_KEY).get("master_key");

    assertError(as(other).get("/accounts/" + id).then(), 404, "ACC_NOT_FOUND");
    as(other).get("/accounts").then().statusCode(200).body("$", hasSize(0));
    json(other)
        .body(
            Map.of(
                "filters", List.of(Map.of("field", "account_id", "operator", "eq", "value", id))))
        .post("/accounts/filter")
        .then()
        .statusCode(200)
        .body("$", hasSize(0));
    assertError(as(master).get("/accounts/acc_missing").then(), 404, "ACC_NOT_FOUND");
  }

  // api TestGetAllAccounts, TestFilterAccounts
  @Test
  void listAndFilterUseTheAccountsWhitelist() {
    String bank = UUID.randomUUID().toString();
    Map<String, Object> unique = new HashMap<>(fresh(person, "6000000001"));
    unique.put("bank_name", bank);
    String id = json(master).body(unique).post("/accounts").then().extract().path("account_id");
    json(master).body(fresh(person, "6000000002")).post("/accounts").then().statusCode(201);

    as(master).get("/accounts").then().statusCode(200).body("$", hasSize(2));
    as(master).get("/accounts?limit=1").then().body("$", hasSize(1));
    as(master)
        .get("/accounts?bank_name_eq=" + bank)
        .then()
        .body("$", hasSize(1))
        .body("[0].account_id", org.hamcrest.Matchers.equalTo(id));
    json(master)
        .body(
            Map.of(
                "filters", List.of(Map.of("field", "bank_name", "operator", "eq", "value", bank))))
        .post("/accounts/filter")
        .then()
        .statusCode(200)
        .body("$", hasSize(1))
        .body("[0].account_id", org.hamcrest.Matchers.equalTo(id));
    json(master)
        .body(
            Map.of(
                "filters",
                List.of(Map.of("field", "bank_name", "operator", "eq", "value", bank)),
                "include_count",
                true))
        .post("/accounts/filter")
        .then()
        .body("total_count", org.hamcrest.Matchers.equalTo(1))
        .body("data[0].account_id", org.hamcrest.Matchers.equalTo(id));
    json(master)
        .body(
            Map.of(
                "filters",
                List.of(Map.of("field", "ledger_id", "operator", "eq", "value", ledger))))
        .post("/accounts/filter")
        .then()
        .body("$", hasSize(2));
    assertError(
        json(master).body("{bad").post("/accounts/filter").then(), 400, "GEN_MALFORMED_REQUEST");
    assertError(
        json(master)
            .body(
                Map.of(
                    "filters",
                    List.of(Map.of("field", "bank_name", "operator", "badop", "value", "x"))))
            .post("/accounts/filter")
            .then(),
        400,
        "GEN_VALIDATION_ERROR");
    assertError(
        json(master)
            .body(
                Map.of(
                    "filters",
                    List.of(Map.of("field", "tenant_id", "operator", "eq", "value", "x"))))
            .post("/accounts/filter")
            .then(),
        400,
        "GEN_VALIDATION_ERROR");
  }

  // api TestGenerateMockAccount; 07 §5: under the accounts resource.
  @Test
  void theMockedAccountIsATenDigitNumberAtJblinkBank() {
    as(master)
        .get("/mocked-account")
        .then()
        .statusCode(200)
        .body("bank_name", org.hamcrest.Matchers.equalTo("Jblink Bank"))
        .body("account_number", matchesPattern("[0-9]{10}"));
    as(apiKey(List.of("accounts:read"))).get("/mocked-account").then().statusCode(200);
    assertError(
        as(apiKey(List.of("ledgers:read"))).get("/mocked-account").then(),
        403,
        "AUTH_INSUFFICIENT_PERMISSIONS");
  }

  // TestCreateAccountWithExternalGenerator, end to end through WireMock.
  @Test
  void aMissingNumberComesFromTheGeneratorWithItsAuthorizationHeader(CapturedOutput output) {
    GENERATOR.stubFor(
        get("/generateAccount")
            .willReturn(
                okJson("{\"account_number\": \"7712345678\", \"bank_name\": \"Gen Bank\"}")));

    Map<String, Object> body = new HashMap<>(fresh(person, "x"));
    body.remove("number");
    body.remove("bank_name");
    json(master)
        .body(body)
        .post("/accounts")
        .then()
        .statusCode(201)
        .body("number", org.hamcrest.Matchers.equalTo("7712345678"))
        .body("bank_name", org.hamcrest.Matchers.equalTo("Gen Bank"));
    GENERATOR.verify(
        getRequestedFor(urlEqualTo("/generateAccount"))
            .withHeader("Authorization", equalTo("Bearer gen-token")));
    assertThat(output.getAll()).doesNotContain("7712345678").doesNotContain("gen-token");
  }

  @Test
  void aFailingOrSlowGeneratorIs500AccGenerationFailedAndCreatesNothing(CapturedOutput output) {
    Map<String, Object> body = new HashMap<>(fresh(person, "x"));
    body.remove("number");

    GENERATOR.stubFor(
        get("/generateAccount")
            .willReturn(
                aResponse().withStatus(502).withBody("{\"account_number\":\"9988776655\"}")));
    assertError(json(master).body(body).post("/accounts").then(), 500, "ACC_GENERATION_FAILED");

    GENERATOR.stubFor(
        get("/generateAccount")
            .willReturn(
                okJson("{\"account_number\": \"9988776655\", \"bank_name\": \"b\"}")
                    .withFixedDelay(3_000)));
    assertError(json(master).body(body).post("/accounts").then(), 500, "ACC_GENERATION_FAILED");

    as(master).get("/accounts").then().body("$", hasSize(0));
    as(master).get("/balances").then().body("$", hasSize(0));
    assertThat(output.getAll()).doesNotContain("9988776655");
  }

  // 07 §5 (security review): an embedded entity needs its own read scope, so accounts:read alone
  // cannot read identity PII, a balance or a ledger through include.
  @Test
  void includeNeedsTheReadScopeOfEachEmbeddedResource() {
    String id =
        json(master)
            .body(fresh(person, "8100000001"))
            .post("/accounts")
            .then()
            .statusCode(201)
            .extract()
            .path("account_id");

    String accountsOnly = apiKey(List.of("accounts:read"));
    as(accountsOnly).get("/accounts/" + id).then().statusCode(200);
    for (String include : List.of("identity", "balance", "ledger", "balance,identity")) {
      assertError(
          as(accountsOnly).get("/accounts/" + id + "?include=" + include).then(),
          403,
          "AUTH_INSUFFICIENT_PERMISSIONS");
    }

    String withIdentities = apiKey(List.of("accounts:read", "identities:read"));
    as(withIdentities)
        .get("/accounts/" + id + "?include=identity")
        .then()
        .statusCode(200)
        .body("identity.first_name", org.hamcrest.Matchers.equalTo("Ann"));
    assertError(
        as(withIdentities).get("/accounts/" + id + "?include=identity,balance").then(),
        403,
        "AUTH_INSUFFICIENT_PERMISSIONS");

    String all =
        apiKey(List.of("accounts:read", "identities:read", "balances:read", "ledgers:read"));
    as(all)
        .get("/accounts/" + id + "?include=balance,identity,ledger")
        .then()
        .statusCode(200)
        .body("balance", notNullValue())
        .body("ledger", notNullValue());
  }

  // Security review: the ledger_id + identity_id path creates a balance, so it needs
  // balances:write; defaulting the name reads the identity, so that needs identities:read. Item 15
  // (security over parity): linking an existing ledger, identity or balance needs its read scope.
  @Test
  void creatingTheBalanceNeedsBalancesWriteAndDefaultingTheNameNeedsIdentitiesRead() {
    String linker = apiKey(List.of("accounts:write", "ledgers:read", "identities:read"));
    String accountsWriter = apiKey(List.of("accounts:write"));
    assertError(
        json(accountsWriter).body(named(fresh(person, "8200000001"))).post("/accounts").then(),
        403,
        "AUTH_INSUFFICIENT_PERMISSIONS");
    assertError(
        json(linker).body(named(fresh(person, "8200000001"))).post("/accounts").then(),
        403,
        "AUTH_INSUFFICIENT_PERMISSIONS");
    as(master).get("/balances").then().body("$", hasSize(0));
    as(master).get("/accounts").then().body("$", hasSize(0));

    String withBalances =
        apiKey(List.of("accounts:write", "balances:write", "ledgers:read", "identities:read"));
    json(withBalances)
        .body(named(fresh(person, "8200000001")))
        .post("/accounts")
        .then()
        .statusCode(201);
    json(withBalances)
        .body(fresh(person, "8200000002"))
        .post("/accounts")
        .then()
        .statusCode(201)
        .body("name", org.hamcrest.Matchers.equalTo("Ann Bello"));

    // On an existing balance no balance is created, but linking it needs balances:read, and the
    // identity it names needs identities:read.
    String balance =
        created("/balances", Map.of("ledger_id", ledger, "currency", "USD"), "balance_id");
    Map<String, Object> onBalance = new HashMap<>();
    onBalance.put("balance_id", balance);
    onBalance.put("identity_id", person);
    onBalance.put("number", "8200000003");
    onBalance.put("bank_name", "b");
    assertError(
        json(accountsWriter).body(named(onBalance)).post("/accounts").then(),
        403,
        "AUTH_INSUFFICIENT_PERMISSIONS");
    assertError(
        json(apiKey(List.of("accounts:write", "balances:read")))
            .body(named(onBalance))
            .post("/accounts")
            .then(),
        403,
        "AUTH_INSUFFICIENT_PERMISSIONS");
    json(apiKey(List.of("accounts:write", "balances:read", "identities:read")))
        .body(named(onBalance))
        .post("/accounts")
        .then()
        .statusCode(201);
    // The master key passes, as everywhere.
    Map<String, Object> other = new HashMap<>(onBalance);
    other.put("number", "8200000004");
    other.put(
        "balance_id",
        created("/balances", Map.of("ledger_id", ledger, "currency", "USD"), "balance_id"));
    json(master).body(named(other)).post("/accounts").then().statusCode(201);
  }

  private static Map<String, Object> named(Map<String, Object> body) {
    Map<String, Object> copy = new HashMap<>(body);
    copy.put("name", "Named Account");
    return copy;
  }

  // 08 §7 / 05 §7: an account naming an identity blocks its deletion.
  @Test
  void anAccountBlocksTheDeletionOfItsIdentity() {
    String balance =
        created("/balances", Map.of("ledger_id", ledger, "currency", "USD"), "balance_id");
    json(master)
        .body(
            Map.of(
                "balance_id",
                balance,
                "identity_id",
                person,
                "number",
                "8000000001",
                "bank_name",
                "b"))
        .post("/accounts")
        .then()
        .statusCode(201)
        .body("identity_id", org.hamcrest.Matchers.equalTo(person));
    assertError(as(master).delete("/identities/" + person).then(), 409, "GEN_CONFLICT");
  }

  private Map<String, Object> fresh(String identityId, String number) {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("ledger_id", ledger);
    body.put("identity_id", identityId);
    body.put("currency", "USD");
    body.put("number", number);
    body.put("bank_name", "Test Bank");
    return body;
  }

  private String created(String path, Map<String, Object> body, String idField) {
    return json(master).body(body).post(path).then().statusCode(201).extract().path(idField);
  }

  private String apiKey(List<String> scopes) {
    Map<String, Object> body = new HashMap<>();
    body.put("name", "accounts-it");
    body.put("owner", "owner_accounts");
    body.put("scopes", scopes);
    body.put("expires_at", Instant.now().plus(1, ChronoUnit.DAYS).toString());
    return json(master).body(body).post("/api-keys").then().statusCode(201).extract().path("key");
  }

  /** Top-level keys of a JSON object, in document order. */
  private static List<String> keys(String json) {
    List<String> keys = new ArrayList<>();
    tools.jackson.databind.JsonNode tree =
        tools.jackson.databind.json.JsonMapper.builder().build().readTree(json);
    tree.propertyNames().forEach(keys::add);
    return keys;
  }

  private RequestSpecification as(String key) {
    return given().port(port).header("X-Jblink-Key", key);
  }

  private RequestSpecification json(String key) {
    return as(key).contentType(ContentType.JSON);
  }

  private static ValidatableResponse legacyError(ValidatableResponse response) {
    return response
        .statusCode(400)
        .body("error_detail.code", org.hamcrest.Matchers.equalTo("GEN_VALIDATION_ERROR"))
        .body("errors", notNullValue());
  }

  private static void assertError(ValidatableResponse response, int status, String code) {
    response
        .statusCode(status)
        .contentType(ContentType.JSON)
        .body("error_detail.code", org.hamcrest.Matchers.equalTo(code));
  }
}
