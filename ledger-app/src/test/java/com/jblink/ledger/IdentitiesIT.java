package com.jblink.ledger;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasKey;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.matchesPattern;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.startsWith;

import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import io.restassured.http.ContentType;
import io.restassured.response.ValidatableResponse;
import io.restassured.specification.RequestSpecification;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;

/**
 * Ticket 29 over HTTP (05 §7, §13; 07 §8; 08 §7; 09 §2; 10 §4). Ports Jblink {@code
 * api/identity_test.go} and {@code api/identity_tokenization_api_test.go} (scenario names in the
 * comments), and runs the PII-in-logs check: every identity flow, errors included, with
 * recognisable values, then a scan of everything logged.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "ledger.security.platform-admin-key=" + IdentitiesIT.PLATFORM_KEY,
      "ledger.tenancy.master-key-bcrypt-cost=4",
      "ledger.tokenization.local-secret=" + IdentitiesIT.SECRET,
      "logging.level.com.jblink=DEBUG",
      "logging.level.ledger.audit=INFO"
    })
@Import(LedgerContainersConfiguration.class)
@ExtendWith(OutputCaptureExtension.class)
class IdentitiesIT {

  static final String PLATFORM_KEY = "platform-it-key-identities-01";
  static final String SECRET = "12345678901234567890123456789012";
  static final String UUID_V7 =
      "[0-9a-f]{8}-[0-9a-f]{4}-7[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}";

  /** Values that must never appear in a log line (09 §2). */
  static final String FIRST = "Zebulonius";

  static final String LAST = "Quixotevska";
  static final String OTHER = "Marmaduke";
  static final String EMAIL = "zebulonius.pii@example.test";
  static final String PHONE = "+15550109876";
  static final String STREET = "77 Quokkaburrow Lane";
  static final String POST_CODE = "QX9 7ZZ";

  @LocalServerPort int port;

  String master;

  @BeforeEach
  void tenant() {
    master = TestTenants.create(port, PLATFORM_KEY).get("master_key");
  }

  // api TestCreateIdentity, TestGetIdentity
  @Test
  void createReturns201WithAnIdtIdAndEveryJblinkField() {
    String id =
        create(person())
            .statusCode(201)
            .body("identity_id", matchesPattern("idt_" + UUID_V7))
            .body("first_name", equalTo(FIRST))
            .body("dob", equalTo("1990-01-02T00:00:00Z"))
            .body("created_at", matchesPattern(".*Z"))
            .body("meta_data.tier", equalTo("gold"))
            .extract()
            .path("identity_id");

    as(master)
        .get("/identities/" + id)
        .then()
        .statusCode(200)
        .body("identity_id", equalTo(id))
        .body("last_name", equalTo(LAST))
        .body("category", equalTo("individual"));
  }

  @Test
  void anOrganisationIdentityNeedsNoPersonalName() {
    create(Map.of("organization_name", "Acme Ltd", "identity_type", "organization"))
        .statusCode(201)
        .body("first_name", equalTo(""))
        .body("last_name", equalTo(""))
        .body("$", not(hasKey("dob")))
        .body("meta_data", equalTo(Map.of()));
  }

  @Test
  void unknownIdentitiesAre404AndBadBodies400() {
    assertError(as(master).get("/identities/idt_missing").then(), 404, "IDT_NOT_FOUND");
    assertError(json(master).body("{").post("/identities").then(), 400, "GEN_MALFORMED_REQUEST");
    assertError(
        json(master).body(Map.of("dob", "yesterday")).post("/identities").then(),
        400,
        "IDT_VALIDATION_ERROR");
  }

  // api TestUpdateIdentity
  @Test
  void putUpdatesTheSentFieldsAndAnswersWithAMessage() {
    String id = createdId();

    json(master)
        .body(Map.of("first_name", "Renamed", "meta_data", Map.of("region", "EU")))
        .put("/identities/" + id)
        .then()
        .statusCode(200)
        .body("message", equalTo("Identity updated successfully"));
    as(master)
        .get("/identities/" + id)
        .then()
        .body("first_name", equalTo("Renamed"))
        .body("last_name", equalTo(LAST))
        .body("meta_data.tier", equalTo("gold"))
        .body("meta_data.region", equalTo("EU"));
    assertError(
        json(master).body(Map.of("first_name", "x")).put("/identities/idt_missing").then(),
        404,
        "IDT_NOT_FOUND");
  }

  // api TestGetAllIdentities, TestFilterIdentities
  @Test
  void listAndFilterUseTheIdentitiesWhitelist() {
    String corporate = createdId(Map.of("organization_name", "Acme", "category", "corporate"));
    createdId(Map.of("first_name", "Ann", "category", "individual"));

    as(master).get("/identities").then().statusCode(200).body("$", hasSize(2));
    as(master)
        .get("/identities?category_eq=corporate")
        .then()
        .statusCode(200)
        .body("identity_id", containsInAnyOrder(corporate));
    as(master).get("/identities?limit=1").then().body("$", hasSize(1));
    json(master)
        .body(
            Map.of(
                "filters",
                List.of(Map.of("field", "category", "operator", "eq", "value", "corporate")),
                "include_count",
                true))
        .post("/identities/filter")
        .then()
        .statusCode(200)
        .body("total_count", equalTo(1))
        .body("data[0].identity_id", equalTo(corporate));
    assertError(
        json(master)
            .body(
                Map.of(
                    "filters",
                    List.of(Map.of("field", "tenant_id", "operator", "eq", "value", "x"))))
            .post("/identities/filter")
            .then(),
        400,
        "GEN_VALIDATION_ERROR");
  }

  // 08 §7, Jblink TestDeleteIdentity
  @Test
  void deleteIsHardAndRefusedWhileABalanceReferencesTheIdentity() {
    String used = createdId();
    String unused = createdId();
    json(master)
        .body(Map.of("ledger_id", "general_ledger_id", "currency", "USD", "identity_id", used))
        .post("/balances")
        .then()
        .statusCode(201);

    assertError(as(master).delete("/identities/" + used).then(), 409, "GEN_CONFLICT");
    as(master)
        .delete("/identities/" + unused)
        .then()
        .statusCode(200)
        .body("message", equalTo("Identity deleted successfully"));
    assertError(as(master).get("/identities/" + unused).then(), 404, "IDT_NOT_FOUND");
    assertError(as(master).delete("/identities/" + unused).then(), 404, "IDT_NOT_FOUND");
  }

  // 07 §2, 10 §6: RLS isolation of the identity table end to end.
  @Test
  void anotherTenantCannotSeeChangeTokenizeOrDeleteTheIdentity() {
    String id = createdId();
    String other = TestTenants.create(port, PLATFORM_KEY).get("master_key");

    assertError(as(other).get("/identities/" + id).then(), 404, "IDT_NOT_FOUND");
    assertError(
        json(other).body(Map.of("first_name", "x")).put("/identities/" + id).then(),
        404,
        "IDT_NOT_FOUND");
    assertError(as(other).delete("/identities/" + id).then(), 404, "IDT_NOT_FOUND");
    assertError(
        as(other).post("/identities/" + id + "/tokenize/first_name").then(), 404, "IDT_NOT_FOUND");
    as(other).get("/identities").then().body("$", hasSize(0));
    json(other)
        .body(Map.of("meta_data", Map.of("k", "v")))
        .post("/" + id + "/metadata")
        .then()
        .statusCode(404);
    as(master).get("/identities/" + id).then().statusCode(200).body("first_name", equalTo(FIRST));
  }

  // TestTokenizeIdentityField, TestDetokenizeIdentityField, TestGetTokenizedFields
  @Test
  void tokenizeSingleFieldsThenDetokenizeThem() {
    String id = createdId();

    as(master)
        .post("/identities/" + id + "/tokenize/firstName")
        .then()
        .statusCode(200)
        .body("message", equalTo("Field tokenized successfully"));
    as(master)
        .get("/identities/" + id)
        .then()
        .body("first_name", startsWith("FPT:"))
        .body("first_name", not(containsString(FIRST)))
        .body("meta_data.tokenized_fields.first_name", equalTo(true));
    as(master)
        .post("/identities/" + id + "/tokenize/email_address?mode=standard")
        .then()
        .statusCode(200);
    as(master)
        .get("/identities/" + id)
        .then()
        .body("email_address", matchesPattern("[A-Za-z0-9+/=]+"));
    as(master)
        .get("/identities/" + id + "/tokenized-fields")
        .then()
        .statusCode(200)
        .body("tokenized_fields", containsInAnyOrder("first_name", "email_address"));
    as(master)
        .get("/identities/" + id + "/detokenize/first_name")
        .then()
        .statusCode(200)
        .body("field", equalTo("first_name"))
        .body("value", equalTo(FIRST));

    // Already tokenized / Non-tokenizable field / Nonexistent identity / not tokenized
    assertError(
        as(master).post("/identities/" + id + "/tokenize/firstName").then(),
        409,
        "IDT_FIELD_ALREADY_TOKENIZED");
    assertError(
        as(master).post("/identities/" + id + "/tokenize/category").then(),
        400,
        "IDT_FIELD_NOT_TOKENIZABLE");
    assertError(
        as(master).post("/identities/idt_nonexistent/tokenize/firstName").then(),
        404,
        "IDT_NOT_FOUND");
    assertError(
        as(master).get("/identities/" + id + "/detokenize/phone_number").then(),
        400,
        "IDT_FIELD_NOT_TOKENIZED");
  }

  // Security review: detokenizing returns plaintext, so a read-only key may not do it on either
  // route; identities:write may.
  @Test
  void aReadOnlyKeyCannotDetokenize() {
    String id = createdId();
    as(master).post("/identities/" + id + "/tokenize/first_name").then().statusCode(200);
    String reader = apiKey(List.of("identities:read"));
    String writer = apiKey(List.of("identities:write"));

    as(reader).get("/identities/" + id).then().statusCode(200);
    assertError(
        as(reader).get("/identities/" + id + "/detokenize/first_name").then(),
        403,
        "AUTH_INSUFFICIENT_PERMISSIONS");
    assertError(
        json(reader).body(Map.of()).post("/identities/" + id + "/detokenize").then(),
        403,
        "AUTH_INSUFFICIENT_PERMISSIONS");
    as(writer)
        .get("/identities/" + id + "/detokenize/first_name")
        .then()
        .statusCode(200)
        .body("value", equalTo(FIRST));
  }

  // TestTokenizeIdentityBatch, TestDetokenizeIdentityBatch
  @Test
  void batchTokenizeAndDetokenize() {
    String id = createdId();

    json(master)
        .body(Map.of("fields", List.of("first_name", "phone_number", "street")))
        .post("/identities/" + id + "/tokenize")
        .then()
        .statusCode(200)
        .body("message", equalTo("Fields tokenized successfully"));
    assertError(
        json(master)
            .body(Map.of("fields", List.of()))
            .post("/identities/" + id + "/tokenize")
            .then(),
        400,
        "GEN_VALIDATION_ERROR");
    json(master)
        .body(Map.of("fields", List.of("street")))
        .post("/identities/" + id + "/detokenize")
        .then()
        .statusCode(200)
        .body("fields", equalTo(Map.of("street", STREET)));
    json(master)
        .body(Map.of("fields", List.of()))
        .post("/identities/" + id + "/detokenize")
        .then()
        .statusCode(200)
        .body(
            "fields",
            equalTo(Map.of("first_name", FIRST, "phone_number", PHONE, "street", STREET)));
  }

  // TestUpdateIdentityMetadataKeepsTokenizedFields, TestPutIdentityCannotChangeTokenizedFields
  @Test
  void clientsCannotChangeTheTokenizationRecord() {
    String id = createdId();
    as(master).post("/identities/" + id + "/tokenize/first_name").then().statusCode(200);

    Map<String, Object> meta = new HashMap<>();
    meta.put("tier", "platinum");
    meta.put("tokenized_fields", null);
    json(master).body(Map.of("meta_data", meta)).put("/identities/" + id).then().statusCode(200);
    json(master)
        .body(Map.of("meta_data", Map.of("tokenized_fields", Map.of("last_name", true))))
        .post("/" + id + "/metadata")
        .then()
        .statusCode(200);

    as(master)
        .get("/identities/" + id + "/tokenized-fields")
        .then()
        .body("tokenized_fields", containsInAnyOrder("first_name"));
    as(master).get("/identities/" + id).then().body("meta_data.tier", equalTo("platinum"));
  }

  // 09 §2, 10 §4 (phase 5 exit): no identity value, secret or body ever reaches the logs.
  @Test
  void identityFlowsNeverLogPersonalData(CapturedOutput output) {
    String id = createdId();
    json(master)
        .body(Map.of("street", STREET, "post_code", POST_CODE, "other_names", OTHER))
        .put("/identities/" + id)
        .then()
        .statusCode(200);
    json(master)
        .body(Map.of("fields", List.of("first_name", "last_name", "email_address", "post_code")))
        .post("/identities/" + id + "/tokenize")
        .then()
        .statusCode(200);
    json(master)
        .body(Map.of("first_name", FIRST + "Again"))
        .put("/identities/" + id)
        .then()
        .statusCode(200);
    as(master).get("/identities/" + id + "/detokenize/last_name").then().statusCode(200);
    json(master).body(Map.of()).post("/identities/" + id + "/detokenize").then().statusCode(200);
    as(master).get("/identities?first_name_eq=" + FIRST).then().statusCode(200);
    json(master)
        .body(
            Map.of(
                "filters",
                List.of(Map.of("field", "email_address", "operator", "eq", "value", EMAIL))))
        .post("/identities/filter")
        .then()
        .statusCode(200);
    json(master)
        .body(Map.of("meta_data", Map.of("note", "x")))
        .post("/" + id + "/metadata")
        .then()
        .statusCode(200);
    // Error paths: a malformed body and a bad date carrying PII, a bad field, a missing identity.
    json(master)
        .body("{\"first_name\": \"" + FIRST + "\", ")
        .post("/identities")
        .then()
        .statusCode(400);
    json(master)
        .body(Map.of("first_name", FIRST, "dob", PHONE))
        .post("/identities")
        .then()
        .statusCode(400);
    as(master).post("/identities/" + id + "/tokenize/category").then().statusCode(400);
    as(master).get("/identities/idt_missing/detokenize/first_name").then().statusCode(404);
    String blocked = createdId();
    json(master)
        .body(Map.of("ledger_id", "general_ledger_id", "currency", "EUR", "identity_id", blocked))
        .post("/balances")
        .then()
        .statusCode(201);
    as(master).delete("/identities/" + blocked).then().statusCode(409);

    String logs = output.getAll();
    assertThat(logs)
        .as("the identity flows ran and were audited")
        .contains("identity_detokenized")
        .contains(id);
    for (String value :
        List.of(FIRST, LAST, OTHER, EMAIL, PHONE, STREET, POST_CODE, "Quokkaburrow", SECRET)) {
      assertThat(logs).as("no log line carries %s", value).doesNotContain(value);
    }
    assertThat(logs).doesNotContain(master);
  }

  @Test
  void everyDetokenizeIsAuditedWithFieldNamesOnly(CapturedOutput output) {
    String id = createdId();
    as(master).post("/identities/" + id + "/tokenize/last_name").then().statusCode(200);
    as(master).get("/identities/" + id + "/detokenize/last_name").then().statusCode(200);

    assertThat(output.getAll().lines().filter(l -> l.contains("audit event=identity_detokenized")))
        .singleElement()
        .asString()
        .contains("identity_id=" + id)
        .contains("principal=master_key")
        .contains("fields=last_name")
        .contains("tenant_id=")
        .doesNotContain(LAST);
  }

  private static Map<String, Object> person() {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("identity_type", "individual");
    body.put("first_name", FIRST);
    body.put("last_name", LAST);
    body.put("email_address", EMAIL);
    body.put("phone_number", PHONE);
    body.put("street", STREET);
    body.put("country", "NG");
    body.put("category", "individual");
    body.put("dob", "1990-01-02T00:00:00Z");
    body.put("meta_data", Map.of("tier", "gold"));
    return body;
  }

  private String createdId() {
    return createdId(person());
  }

  private String createdId(Map<String, Object> body) {
    return create(body).statusCode(201).extract().path("identity_id");
  }

  private ValidatableResponse create(Map<String, Object> body) {
    return json(master).body(body).post("/identities").then();
  }

  private String apiKey(List<String> scopes) {
    Map<String, Object> body = new HashMap<>();
    body.put("name", "identities-it");
    body.put("owner", "owner_identities");
    body.put("scopes", scopes);
    body.put("expires_at", Instant.now().plus(1, ChronoUnit.DAYS).toString());
    return json(master).body(body).post("/api-keys").then().statusCode(201).extract().path("key");
  }

  private RequestSpecification as(String key) {
    return given().port(port).header("X-Jblink-Key", key);
  }

  private RequestSpecification json(String key) {
    return as(key).contentType(ContentType.JSON);
  }

  private static void assertError(ValidatableResponse response, int status, String code) {
    response
        .statusCode(status)
        .contentType(ContentType.JSON)
        .body("error_detail.code", equalTo(code));
  }
}
