package com.jblink.ledger;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.matchesPattern;

import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import io.restassured.http.ContentType;
import io.restassured.path.json.JsonPath;
import io.restassured.response.ValidatableResponse;
import io.restassured.specification.RequestSpecification;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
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
 * Ticket 35 matching rules over HTTP against PostgreSQL (05 §11, 08 §5.2, 06 §3, 07 §5). Ports the
 * rule scenarios of Jblink {@code api/reconciliation_api_test.go} and the service cases of {@code
 * reconciliation_rules_test.go} (create, update, delete).
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "ledger.security.platform-admin-key=" + MatchingRulesIT.PLATFORM_KEY,
      "ledger.tenancy.master-key-bcrypt-cost=4"
    })
@Import(LedgerContainersConfiguration.class)
class MatchingRulesIT {

  static final String PLATFORM_KEY = "platform-it-key-matching-rules-1";
  static final String UUID_V7 =
      "[0-9a-f]{8}-[0-9a-f]{4}-7[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}";

  @LocalServerPort int port;

  String master;

  @BeforeEach
  void tenant() {
    master = TestTenants.create(port, PLATFORM_KEY).get("master_key");
  }

  // reconciliation_rules_test TestRecon_CreateMatchingRule: success assigns id and timestamps
  @Test
  void createReturns201WithTheRuleAsStored() {
    create(master, rule())
        .statusCode(201)
        .body("rule_id", matchesPattern("rule_" + UUID_V7))
        .body("name", equalTo("amount and reference"))
        .body("description", equalTo("1% drift"))
        .body("created_at", matchesPattern(".*Z"))
        .body("criteria", hasSize(2))
        .body("criteria[0].field", equalTo("amount"))
        .body("criteria[0].operator", equalTo("equals"))
        .body("criteria[0].allowable_drift", equalTo(0.01f))
        .body("criteria[1].field", equalTo("reference"))
        .body("criteria[1].operator", equalTo("contains"))
        .body("criteria[1].value", equalTo(""))
        .body("criteria[1].pattern", equalTo(""))
        .body("criteria[1].allowable_drift", equalTo(80));
  }

  @Test
  void driftIsAnsweredAsTheExactDecimalSent() {
    String body =
        "{\"name\":\"r\",\"criteria\":[{\"field\":\"amount\",\"operator\":\"equals\","
            + "\"allowable_drift\":0.123456789012345678}]}";
    String raw =
        as(master)
            .contentType(ContentType.JSON)
            .body(body)
            .post("/reconciliation/matching-rules")
            .then()
            .statusCode(201)
            .extract()
            .asString();
    assertThat(raw).contains("\"allowable_drift\":0.123456789012345678");
  }

  // TestRecon_CreateMatchingRule: validation failures; TestCreateMatchingRule: Invalid JSON
  @Test
  void anInvalidRuleIs400RuleInvalidAndAMalformedBodyIs400() {
    Map<String, Object> noName = rule();
    noName.remove("name");
    assertError(create(master, noName), 400, "RECON_RULE_INVALID")
        .body("error", equalTo("rule name is required"));
    assertError(create(master, Map.of("name", "r")), 400, "RECON_RULE_INVALID")
        .body("error", equalTo("at least one matching criteria is required"));
    assertError(
            create(
                master, Map.of("name", "r", "criteria", List.of(crit("narration", "equals", 0)))),
            400,
            "RECON_RULE_INVALID")
        .body("error", equalTo("invalid field"));
    assertError(
            create(master, Map.of("name", "r", "criteria", List.of(crit("amount", "regex", 0)))),
            400,
            "RECON_RULE_INVALID")
        .body("error", equalTo("invalid operator"));
    assertError(
            create(master, Map.of("name", "r", "criteria", List.of(crit("amount", "equals", 1.5)))),
            400,
            "RECON_RULE_INVALID")
        .body(
            "error",
            equalTo("drift for amount must be between 0 and 1 (fraction, e.g. 0.01 = 1%)"));
    assertError(
        create(master, Map.of("name", "r", "criteria", List.of(crit("date", "equals", -1)))),
        400,
        "RECON_RULE_INVALID");
    assertError(
        create(
            master, Map.of("name", "r", "criteria", List.of(crit("description", "contains", 101)))),
        400,
        "RECON_RULE_INVALID");
    as(master)
        .contentType(ContentType.JSON)
        .body("invalid json")
        .post("/reconciliation/matching-rules")
        .then()
        .statusCode(400);
  }

  // TestRecon_UpdateMatchingRule: preserves created_at, advances updated_at
  @Test
  void updateReplacesTheRuleKeepsCreatedAtAndAdvancesUpdatedAt() {
    JsonPath created = create(master, rule()).statusCode(201).extract().jsonPath();
    String id = created.getString("rule_id");

    JsonPath updated =
        as(master)
            .contentType(ContentType.JSON)
            .body(Map.of("name", "date only", "criteria", List.of(crit("date", "equals", 3600))))
            .put("/reconciliation/matching-rules/" + id)
            .then()
            .statusCode(200)
            .body("rule_id", equalTo(id))
            .body("name", equalTo("date only"))
            .body("description", equalTo(""))
            .body("criteria", hasSize(1))
            .body("criteria[0].allowable_drift", equalTo(3600))
            .extract()
            .jsonPath();
    assertThat(updated.getString("created_at")).isEqualTo(created.getString("created_at"));
    assertThat(Instant.parse(updated.getString("updated_at")))
        .isAfter(Instant.parse(created.getString("updated_at")));

    // the same validation applies
    assertError(
        as(master)
            .contentType(ContentType.JSON)
            .body(Map.of("name", "", "criteria", List.of(crit("date", "equals", 1))))
            .put("/reconciliation/matching-rules/" + id)
            .then(),
        400,
        "RECON_RULE_INVALID");
  }

  // TestRecon_UpdateMatchingRule: not found; TestUpdateMatchingRule: Missing rule ID / Invalid JSON
  @Test
  void updatingAnUnknownRuleIs404() {
    assertError(
        as(master)
            .contentType(ContentType.JSON)
            .body(rule())
            .put("/reconciliation/matching-rules/rule_nonexistent")
            .then(),
        404,
        "RECON_RULE_NOT_FOUND");
    as(master)
        .contentType(ContentType.JSON)
        .body(rule())
        .put("/reconciliation/matching-rules/")
        .then()
        .statusCode(404);
    as(master)
        .contentType(ContentType.JSON)
        .body("invalid json")
        .put("/reconciliation/matching-rules/rule_x")
        .then()
        .statusCode(400);
  }

  // TestRecon_DeleteMatchingRule; TestDeleteMatchingRule: Missing rule ID / non-existent rule
  @Test
  void deleteAnswersTheJblinkMessageAndASecondDeleteIs404() {
    String id = create(master, rule()).statusCode(201).extract().path("rule_id");

    as(master)
        .delete("/reconciliation/matching-rules/" + id)
        .then()
        .statusCode(200)
        .body("message", equalTo("Matching rule deleted successfully"));
    assertError(
        as(master).delete("/reconciliation/matching-rules/" + id).then(),
        404,
        "RECON_RULE_NOT_FOUND");
    as(master).delete("/reconciliation/matching-rules/").then().statusCode(404);
  }

  // 07 §1–§3: another tenant's rule does not exist for this one
  @Test
  void anotherTenantsRuleIsNotFound() {
    String other = TestTenants.create(port, PLATFORM_KEY).get("master_key");
    String id = create(master, rule()).statusCode(201).extract().path("rule_id");

    assertError(
        as(other)
            .contentType(ContentType.JSON)
            .body(rule())
            .put("/reconciliation/matching-rules/" + id)
            .then(),
        404,
        "RECON_RULE_NOT_FOUND");
    assertError(
        as(other).delete("/reconciliation/matching-rules/" + id).then(),
        404,
        "RECON_RULE_NOT_FOUND");
    as(master)
        .contentType(ContentType.JSON)
        .body(rule())
        .put("/reconciliation/matching-rules/" + id)
        .then()
        .statusCode(200);
  }

  // 07 §5: rule changes need reconciliation:write; DELETE maps to reconciliation:delete
  @Test
  void ruleChangesNeedTheReconciliationScope() {
    String read = apiKey(List.of("reconciliation:read"));
    String write = apiKey(List.of("reconciliation:write"));
    String delete = apiKey(List.of("reconciliation:delete"));
    String ledgers = apiKey(List.of("ledgers:write"));

    assertError(create(read, rule()), 403, "AUTH_INSUFFICIENT_PERMISSIONS");
    assertError(create(ledgers, rule()), 403, "AUTH_INSUFFICIENT_PERMISSIONS");
    String id = create(write, rule()).statusCode(201).extract().path("rule_id");
    assertError(
        as(read)
            .contentType(ContentType.JSON)
            .body(rule())
            .put("/reconciliation/matching-rules/" + id)
            .then(),
        403,
        "AUTH_INSUFFICIENT_PERMISSIONS");
    as(write)
        .contentType(ContentType.JSON)
        .body(rule())
        .put("/reconciliation/matching-rules/" + id)
        .then()
        .statusCode(200);
    assertError(
        as(write).delete("/reconciliation/matching-rules/" + id).then(),
        403,
        "AUTH_INSUFFICIENT_PERMISSIONS");
    as(delete).delete("/reconciliation/matching-rules/" + id).then().statusCode(200);
  }

  private static Map<String, Object> rule() {
    Map<String, Object> rule = new HashMap<>();
    rule.put("name", "amount and reference");
    rule.put("description", "1% drift");
    Map<String, Object> amount = crit("amount", "equals", 0.01);
    Map<String, Object> reference = new HashMap<>();
    reference.put("field", "reference");
    reference.put("operator", "contains");
    reference.put("allowable_drift", 80);
    rule.put("criteria", List.of(amount, reference));
    return rule;
  }

  private static Map<String, Object> crit(String field, String operator, Object drift) {
    Map<String, Object> c = new HashMap<>();
    c.put("field", field);
    c.put("operator", operator);
    c.put("value", "");
    c.put("pattern", "");
    c.put("allowable_drift", drift);
    return c;
  }

  private ValidatableResponse create(String key, Map<String, Object> body) {
    return as(key)
        .contentType(ContentType.JSON)
        .body(body)
        .post("/reconciliation/matching-rules")
        .then();
  }

  private String apiKey(List<String> scopes) {
    Map<String, Object> body = new HashMap<>();
    body.put("name", "ci");
    body.put("owner", "owner_" + UUID.randomUUID());
    body.put("scopes", scopes);
    body.put("expires_at", Instant.now().plus(1, ChronoUnit.DAYS).toString());
    return as(master)
        .contentType(ContentType.JSON)
        .body(body)
        .post("/api-keys")
        .then()
        .statusCode(201)
        .extract()
        .path("key");
  }

  private RequestSpecification as(String key) {
    return given().port(port).header("X-Jblink-Key", key);
  }

  private static ValidatableResponse assertError(
      ValidatableResponse response, int status, String code) {
    return response
        .statusCode(status)
        .contentType(ContentType.JSON)
        .body("error_detail.code", equalTo(code));
  }
}
