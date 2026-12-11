package com.jblink.ledger;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasKey;
import static org.hamcrest.Matchers.matchesPattern;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;

import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import io.restassured.http.ContentType;
import io.restassured.response.ValidatableResponse;
import io.restassured.specification.RequestSpecification;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;

/** Ticket 03 over HTTP: the /admin/tenants API (07 §1) and master-key auth (A-14, 07 §4.3). */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "ledger.security.platform-admin-key=" + TenantAdminAndAuthIT.PLATFORM_KEY,
      "ledger.tenancy.master-key-bcrypt-cost=4"
    })
@Import(LedgerContainersConfiguration.class)
@ExtendWith(OutputCaptureExtension.class)
class TenantAdminAndAuthIT {

  static final String PLATFORM_KEY = "platform-it-key-0123456789";
  static final String UUID_V7 =
      "[0-9a-f]{8}-[0-9a-f]{4}-7[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}";

  @LocalServerPort int port;

  @Test
  void aPlatformAdminCreatesATenantAndGetsItsMasterKeyOnce() {
    ValidatableResponse created =
        asAdmin()
            .contentType(ContentType.JSON)
            .body(Map.of("name", "Acme", "settings", Map.of("enable_queued_checks", true)))
            .post("/admin/tenants")
            .then()
            .statusCode(201)
            .body("tenant_id", matchesPattern("tnt_" + UUID_V7))
            .body("name", equalTo("Acme"))
            .body("status", equalTo("ACTIVE"))
            .body("created_at", matchesPattern(".*Z"));
    String id = created.extract().path("tenant_id");
    created.body("master_key", matchesPattern("mk_" + id + "_[A-Za-z0-9_-]{43}"));

    asAdmin()
        .get("/admin/tenants/" + id)
        .then()
        .statusCode(200)
        .body("tenant_id", equalTo(id))
        .body("settings.enable_queued_checks", equalTo(true))
        .body("master_key", nullValue())
        // jledger ticket 03 (D-103.1): webhook settings are gone and never returned.
        .body("$", not(hasKey("webhook_url")))
        .body("$", not(hasKey("webhook_secret")))
        .body("$", not(hasKey("webhook_secret_set")))
        .body("$", not(hasKey("webhook_headers")));

    asAdmin().get("/admin/tenants?limit=100").then().statusCode(200).body("tenant_id", hasItem(id));
  }

  // Jledger 03 (D-103.1, D-16): a removed webhook setting is an unknown parameter, refused with
  // 400.
  @ParameterizedTest(name = "{0}")
  @ValueSource(strings = {"webhook_url", "webhook_secret", "webhook_headers"})
  void aWebhookSettingIsRefusedAsAnUnknownParameter(String field) {
    Object value = field.equals("webhook_headers") ? Map.of("X-Env", "it") : "https://x.test";
    assertError(
        asAdmin()
            .contentType(ContentType.JSON)
            .body(Map.of("name", "Hooked", field, value))
            .post("/admin/tenants")
            .then(),
        400,
        "GEN_VALIDATION_ERROR");
    String[] t = createTenant();
    assertError(
        asAdmin()
            .contentType(ContentType.JSON)
            .body(Map.of(field, value))
            .patch("/admin/tenants/" + t[0])
            .then(),
        400,
        "GEN_VALIDATION_ERROR");
  }

  // Jledger 09: every tenant response carries an IANA timezone; a bad one is 400.
  @Test
  void theTenantTimezoneIsSetValidatedAndAlwaysReturned() {
    String id =
        asAdmin()
            .contentType(ContentType.JSON)
            .body(Map.of("name", "NoZone"))
            .post("/admin/tenants")
            .then()
            .statusCode(201)
            .body("timezone", equalTo("Asia/Dhaka"))
            .extract()
            .path("tenant_id");

    asAdmin()
        .contentType(ContentType.JSON)
        .body(Map.of("timezone", "Europe/London"))
        .patch("/admin/tenants/" + id)
        .then()
        .statusCode(200)
        .body("timezone", equalTo("Europe/London"));
    asAdmin().get("/admin/tenants/" + id).then().body("timezone", equalTo("Europe/London"));
    asAdmin()
        .get("/admin/tenants?limit=100")
        .then()
        .body("find { it.tenant_id == '" + id + "' }.timezone", equalTo("Europe/London"));

    assertError(
        asAdmin()
            .contentType(ContentType.JSON)
            .body(Map.of("name", "BadZone", "timezone", "Mars/Olympus"))
            .post("/admin/tenants")
            .then(),
        400,
        "TENANT_INVALID_TIMEZONE");
    assertError(
        asAdmin()
            .contentType(ContentType.JSON)
            .body(Map.of("timezone", "+06:00"))
            .patch("/admin/tenants/" + id)
            .then(),
        400,
        "TENANT_INVALID_TIMEZONE");
  }

  @Test
  void aNewTenantSeesOnlyItsOwnGeneralLedgerThroughItsMasterKey() {
    String[] a = createTenant();
    createTenant();

    given()
        .port(port)
        .header("X-Jblink-Key", a[1])
        .get("/test-probe/tenant")
        .then()
        .statusCode(200)
        .body("context", equalTo(a[0]))
        .body("db_setting", equalTo(a[0]))
        .body("general_ledgers", contains("general_ledger_id:" + a[0]));
  }

  @Test
  void patchUpdatesAndSuspensionLocksTheTenantOut() {
    String[] t = createTenant();

    asAdmin()
        .contentType(ContentType.JSON)
        .body(Map.of("status", "SUSPENDED"))
        .patch("/admin/tenants/" + t[0])
        .then()
        .statusCode(200)
        .body("status", equalTo("SUSPENDED"))
        .body("$", not(hasKey("webhook_url")));

    assertError(withKey(t[1]).get("/test-probe/tenant").then(), 403, "TENANT_SUSPENDED");

    asAdmin()
        .contentType(ContentType.JSON)
        .body(Map.of("status", "ACTIVE"))
        .patch("/admin/tenants/" + t[0])
        .then()
        .statusCode(200);
    withKey(t[1]).get("/test-probe/tenant").then().statusCode(200);

    assertError(
        asAdmin()
            .contentType(ContentType.JSON)
            .body(Map.of("status", "DELETED"))
            .patch("/admin/tenants/" + t[0])
            .then(),
        400,
        "GEN_VALIDATION_ERROR");
  }

  @Test
  void everyHooksRouteIsGone() {
    String[] t = createTenant();

    assertError(withKey(t[1]).get("/hooks").then(), 404, "GEN_NOT_FOUND");
    assertError(
        withKey(t[1]).contentType(ContentType.JSON).body(Map.of()).post("/hooks").then(),
        404,
        "GEN_NOT_FOUND");
    assertError(withKey(t[1]).get("/hooks/hook_1").then(), 404, "GEN_NOT_FOUND");
    assertError(
        withKey(t[1]).contentType(ContentType.JSON).body(Map.of()).put("/hooks/hook_1").then(),
        404,
        "GEN_NOT_FOUND");
    assertError(withKey(t[1]).delete("/hooks/hook_1").then(), 404, "GEN_NOT_FOUND");
  }

  @Test
  void rotationReturnsANewKeyAndTheOldOneStopsWorking() {
    String[] t = createTenant();

    String rotated =
        asAdmin()
            .post("/admin/tenants/" + t[0] + "/rotate-master-key")
            .then()
            .statusCode(200)
            .body("master_key", matchesPattern("mk_" + t[0] + "_[A-Za-z0-9_-]{43}"))
            .extract()
            .path("master_key");

    assertError(withKey(t[1]).get("/test-probe/tenant").then(), 401, "AUTH_INVALID_API_KEY");
    withKey(rotated).get("/test-probe/tenant").then().statusCode(200);
  }

  @Test
  void unknownTenantsAre404TenantNotFound() {
    String unknown = "/admin/tenants/tnt_" + UUID.randomUUID();

    assertError(asAdmin().get(unknown).then(), 404, "TENANT_NOT_FOUND");
    assertError(
        asAdmin().contentType(ContentType.JSON).body(Map.of()).patch(unknown).then(),
        404,
        "TENANT_NOT_FOUND");
    assertError(asAdmin().post(unknown + "/rotate-master-key").then(), 404, "TENANT_NOT_FOUND");
  }

  @Test
  void theAdminApiRefusesEveryoneButThePlatformAdmin() {
    String[] t = createTenant();

    assertError(given().port(port).get("/admin/tenants").then(), 401, "AUTH_MISSING_API_KEY");
    assertError(
        given().port(port).header("X-Platform-Key", "wrong").get("/admin/tenants").then(),
        401,
        "AUTH_INVALID_API_KEY");
    assertError(withKey(t[1]).get("/admin/tenants").then(), 403, "AUTH_INSUFFICIENT_PERMISSIONS");
    assertError(
        withKey(t[1]).post("/admin/tenants/" + t[0] + "/rotate-master-key").then(),
        403,
        "AUTH_INSUFFICIENT_PERMISSIONS");
    assertError(
        asAdmin()
            .contentType(ContentType.JSON)
            .body(Map.of("name", ""))
            .post("/admin/tenants")
            .then(),
        400,
        "GEN_VALIDATION_ERROR");
  }

  @Test
  void badCredentialsGetJblinkStyleAuthErrors() {
    String[] t = createTenant();

    assertError(given().port(port).get("/test-probe/tenant").then(), 401, "AUTH_MISSING_API_KEY");
    for (String bad :
        new String[] {
          "not-a-master-key", "mk_tnt_" + UUID.randomUUID() + "_some-secret", t[1] + "tampered"
        }) {
      assertError(withKey(bad).get("/test-probe/tenant").then(), 401, "AUTH_INVALID_API_KEY");
    }
    assertError(asAdmin().get("/test-probe/tenant").then(), 401, "AUTH_MISSING_PRINCIPAL");
  }

  @Test
  void publicPathsStayPublic() {
    given().port(port).get("/").then().statusCode(200);
    given().port(port).get("/health").then().statusCode(200);
    given().port(port).get("/actuator/health/liveness").then().statusCode(200);
    given().port(port).header("X-Jblink-Key", "garbage").get("/health").then().statusCode(200);
  }

  @Test
  void authFailuresAndAdminActionsAreAuditedWithoutSecrets(CapturedOutput output) {
    String[] t = createTenant();
    withKey(t[1] + "x").get("/test-probe/tenant").then().statusCode(401);
    given().port(port).header("X-Platform-Key", "nope-nope").get("/admin/tenants");

    assertThat(output.getAll())
        .contains("audit event=tenant_created tenant_id=" + t[0])
        .contains(
            "audit event=auth_failure code=AUTH_INVALID_API_KEY method=GET path=/test-probe/tenant")
        .doesNotContain(t[1])
        .doesNotContain("nope-nope")
        .doesNotContain(PLATFORM_KEY);
  }

  /** {tenant_id, master_key}. */
  private String[] createTenant() {
    ValidatableResponse r =
        asAdmin()
            .contentType(ContentType.JSON)
            .body(Map.of("name", "t-" + UUID.randomUUID()))
            .post("/admin/tenants")
            .then()
            .statusCode(201);
    return new String[] {r.extract().path("tenant_id"), r.extract().path("master_key")};
  }

  private RequestSpecification asAdmin() {
    return given().port(port).header("X-Platform-Key", PLATFORM_KEY);
  }

  private RequestSpecification withKey(String key) {
    return given().port(port).header("X-Jblink-Key", key);
  }

  private static void assertError(ValidatableResponse response, int status, String code) {
    response
        .statusCode(status)
        .contentType(ContentType.JSON)
        .body("error_detail.code", equalTo(code))
        .body("error", equalTo(response.extract().path("error_detail.message")));
  }
}
