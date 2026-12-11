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
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;

/**
 * Ticket 35 matching rules over HTTP against PostgreSQL (05 §11, 08 §5.2, 06 §3, 07 §5). Ports the
 * rule scenarios of Jblink {@code api/reconciliation_api_test.go} and the service cases of {@code
 * reconciliation_rules_test.go} (create, update, delete).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(LedgerContainersConfiguration.class)
class MatchingRulesIT {

  static final String UUID_V7 =
      "[0-9a-f]{8}-[0-9a-f]{4}-7[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}";

  @LocalServerPort int port;

  /** The caller with every role: the default for the tests that are not about authorisation. */
  static final String MASTER = TestCallers.ALL;

  // reconciliation_rules_test TestRecon_CreateMatchingRule: success assigns id and timestamps
  @Test
  void createReturns201WithTheRuleAsStored() {
    create(MASTER, rule())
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
        as(MASTER)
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
    assertError(create(MASTER, noName), 400, "RECON_RULE_INVALID")
        .body("error", equalTo("rule name is required"));
    assertError(create(MASTER, Map.of("name", "r")), 400, "RECON_RULE_INVALID")
        .body("error", equalTo("at least one matching criteria is required"));
    assertError(
            create(
                MASTER, Map.of("name", "r", "criteria", List.of(crit("narration", "equals", 0)))),
            400,
            "RECON_RULE_INVALID")
        .body("error", equalTo("invalid field"));
    assertError(
            create(MASTER, Map.of("name", "r", "criteria", List.of(crit("amount", "regex", 0)))),
            400,
            "RECON_RULE_INVALID")
        .body("error", equalTo("invalid operator"));
    assertError(
            create(MASTER, Map.of("name", "r", "criteria", List.of(crit("amount", "equals", 1.5)))),
            400,
            "RECON_RULE_INVALID")
        .body(
            "error",
            equalTo("drift for amount must be between 0 and 1 (fraction, e.g. 0.01 = 1%)"));
    assertError(
        create(MASTER, Map.of("name", "r", "criteria", List.of(crit("date", "equals", -1)))),
        400,
        "RECON_RULE_INVALID");
    assertError(
        create(
            MASTER, Map.of("name", "r", "criteria", List.of(crit("description", "contains", 101)))),
        400,
        "RECON_RULE_INVALID");
    as(MASTER)
        .contentType(ContentType.JSON)
        .body("invalid json")
        .post("/reconciliation/matching-rules")
        .then()
        .statusCode(400);
  }

  // TestRecon_UpdateMatchingRule: preserves created_at, advances updated_at
  @Test
  void updateReplacesTheRuleKeepsCreatedAtAndAdvancesUpdatedAt() {
    JsonPath created = create(MASTER, rule()).statusCode(201).extract().jsonPath();
    String id = created.getString("rule_id");

    JsonPath updated =
        as(MASTER)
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
        as(MASTER)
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
        as(MASTER)
            .contentType(ContentType.JSON)
            .body(rule())
            .put("/reconciliation/matching-rules/rule_nonexistent")
            .then(),
        404,
        "RECON_RULE_NOT_FOUND");
    as(MASTER)
        .contentType(ContentType.JSON)
        .body(rule())
        .put("/reconciliation/matching-rules/")
        .then()
        .statusCode(404);
    as(MASTER)
        .contentType(ContentType.JSON)
        .body("invalid json")
        .put("/reconciliation/matching-rules/rule_x")
        .then()
        .statusCode(400);
  }

  // TestRecon_DeleteMatchingRule; TestDeleteMatchingRule: Missing rule ID / non-existent rule
  @Test
  void deleteAnswersTheJblinkMessageAndASecondDeleteIs404() {
    String id = create(MASTER, rule()).statusCode(201).extract().path("rule_id");

    as(MASTER)
        .delete("/reconciliation/matching-rules/" + id)
        .then()
        .statusCode(200)
        .body("message", equalTo("Matching rule deleted successfully"));
    assertError(
        as(MASTER).delete("/reconciliation/matching-rules/" + id).then(),
        404,
        "RECON_RULE_NOT_FOUND");
    as(MASTER).delete("/reconciliation/matching-rules/").then().statusCode(404);
  }

  // 07 §5, ADR 0005: rule changes need reconciliation:write / reconciliation:delete, which the
  // ops_recon role grants; reader and poster are refused.
  @Test
  void ruleChangesNeedTheOpsReconRole() {
    String read = TestCallers.READER;
    String post = TestCallers.POSTER;
    String recon = TestCallers.OPS_RECON;

    assertError(create(read, rule()), 403, "AUTH_INSUFFICIENT_PERMISSIONS");
    assertError(create(post, rule()), 403, "AUTH_INSUFFICIENT_PERMISSIONS");
    String id = create(recon, rule()).statusCode(201).extract().path("rule_id");
    assertError(
        as(read)
            .contentType(ContentType.JSON)
            .body(rule())
            .put("/reconciliation/matching-rules/" + id)
            .then(),
        403,
        "AUTH_INSUFFICIENT_PERMISSIONS");
    as(recon)
        .contentType(ContentType.JSON)
        .body(rule())
        .put("/reconciliation/matching-rules/" + id)
        .then()
        .statusCode(200);
    assertError(
        as(read).delete("/reconciliation/matching-rules/" + id).then(),
        403,
        "AUTH_INSUFFICIENT_PERMISSIONS");
    assertError(
        as(post).delete("/reconciliation/matching-rules/" + id).then(),
        403,
        "AUTH_INSUFFICIENT_PERMISSIONS");
    as(recon).delete("/reconciliation/matching-rules/" + id).then().statusCode(200);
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

  private ValidatableResponse create(String caller, Map<String, Object> body) {
    return as(caller)
        .contentType(ContentType.JSON)
        .body(body)
        .post("/reconciliation/matching-rules")
        .then();
  }

  /** A request as the caller {@code spiffeId}, without a content type. */
  private RequestSpecification as(String spiffeId) {
    return given().port(port).header(TestCallers.HEADER, TestCallers.xfcc(spiffeId));
  }

  private static ValidatableResponse assertError(
      ValidatableResponse response, int status, String code) {
    return response
        .statusCode(status)
        .contentType(ContentType.JSON)
        .body("error_detail.code", equalTo(code));
  }
}
