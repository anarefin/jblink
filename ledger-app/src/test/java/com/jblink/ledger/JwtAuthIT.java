package com.jblink.ledger;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasItem;

import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import com.jblink.ledger.testsupport.LocalJwtIssuer;
import io.restassured.http.ContentType;
import io.restassured.response.ExtractableResponse;
import io.restassured.response.Response;
import io.restassured.response.ValidatableResponse;
import io.restassured.specification.RequestSpecification;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Ticket 12 over HTTP: bearer JWTs from a locally served JWK set (07 §1, §4.2, §5; 10 §4). The
 * tenant comes from the {@code ledger.tenant_id} claim, scopes map onto the API-key scope table,
 * and {@code tenant_admin} / {@code platform_admin} grant master-key and platform rights. Also the
 * JWT variant of Jblink {@code TestInjectAPIKeyToMetadata} (API-11).
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "ledger.security.platform-admin-key=" + JwtAuthIT.PLATFORM_KEY,
      "ledger.security.jwt.scopes-claim=permissions",
      "ledger.tenancy.master-key-bcrypt-cost=4"
    })
@Import(LedgerContainersConfiguration.class)
@ExtendWith(OutputCaptureExtension.class)
class JwtAuthIT {

  static final String PLATFORM_KEY = "platform-it-key-jwt-0123456789";
  static final String TOMORROW = Instant.now().plus(1, ChronoUnit.DAYS).toString();
  static final LocalJwtIssuer IDP = LocalJwtIssuer.shared();

  @DynamicPropertySource
  static void jwt(DynamicPropertyRegistry registry) {
    registry.add("spring.security.oauth2.resourceserver.jwt.issuer-uri", IDP::issuer);
    registry.add("spring.security.oauth2.resourceserver.jwt.jwk-set-uri", IDP::jwkSetUri);
    registry.add(
        "spring.security.oauth2.resourceserver.jwt.audiences", () -> LocalJwtIssuer.AUDIENCE);
  }

  @LocalServerPort int port;

  String tenant;
  String master;

  @BeforeEach
  void tenant() {
    ValidatableResponse r =
        asPlatformKey()
            .contentType(ContentType.JSON)
            .body(Map.of("name", "jwt-" + UUID.randomUUID()))
            .post("/admin/tenants")
            .then()
            .statusCode(201);
    tenant = r.extract().path("tenant_id");
    master = r.extract().path("master_key");
  }

  @Test
  void aValidJwtBindsTheTenantFromItsClaimIntoTheContextAndTheDatabase() {
    bearer(tenantAdmin("user-1"))
        .get("/test-probe/tenant")
        .then()
        .statusCode(200)
        .body("context", equalTo(tenant))
        .body("db_setting", equalTo(tenant))
        .body("general_ledgers", contains("general_ledger_id:" + tenant));
  }

  @Test
  void theTenantClaimMayAlsoBeANestedObjectPath() {
    String token =
        IDP.token("user-nested")
            .claim("ledger", Map.of("tenant_id", tenant))
            .claim("roles", List.of("tenant_admin"))
            .sign();

    bearer(token).get("/test-probe/tenant").then().statusCode(200).body("context", equalTo(tenant));
  }

  @Test
  void expiredWrongIssuerWrongSignatureAndMalformedTokensAre401InvalidBearerToken() {
    String expired =
        IDP.token("user-x")
            .claim("ledger.tenant_id", tenant)
            .expiresAt(Instant.now().minus(1, ChronoUnit.HOURS))
            .sign();
    String otherIssuer =
        IDP.token("user-x")
            .claim("ledger.tenant_id", tenant)
            .issuer("https://elsewhere.example")
            .sign();
    String stranger =
        IDP.token("user-x").claim("ledger.tenant_id", tenant).signedByAStranger().sign();

    for (String token : List.of(expired, otherIssuer, stranger, "not.a.jwt", "garbage")) {
      assertError(bearer(token).get("/api-keys").then(), 401, "AUTH_INVALID_BEARER_TOKEN");
    }
  }

  @Test
  void aValidJwtWithoutATenantIs401MissingPrincipal() {
    String noTenant = IDP.token("user-nt").claim("scope", "ledger:api-keys:read").sign();
    String unknownTenant =
        IDP.token("user-nt")
            .claim("ledger.tenant_id", "tnt_does_not_exist")
            .claim("scope", "ledger:api-keys:read")
            .sign();

    assertError(bearer(noTenant).get("/api-keys").then(), 401, "AUTH_MISSING_PRINCIPAL");
    assertError(bearer(unknownTenant).get("/api-keys").then(), 401, "AUTH_MISSING_PRINCIPAL");
  }

  @Test
  void aSuspendedTenantsJwtIs403AndTheFailureIsAuditedWithoutTheToken(CapturedOutput output) {
    String token = scoped("user-susp", "ledger:api-keys:read");
    bearer(token).get("/api-keys").then().statusCode(200);

    asPlatformKey()
        .contentType(ContentType.JSON)
        .body(Map.of("status", "SUSPENDED"))
        .patch("/admin/tenants/" + tenant)
        .then()
        .statusCode(200);

    assertError(bearer(token).get("/api-keys").then(), 403, "TENANT_SUSPENDED");
    assertThat(output.getAll())
        .contains("event=auth_failure")
        .contains("code=TENANT_SUSPENDED")
        .contains("tenant_id=" + tenant)
        .contains("principal=user-susp")
        .doesNotContain(token);
  }

  /** Same request, same scopes: a JWT and an API key get the same answer (07 §4.2, §5). */
  @ParameterizedTest(name = "{0} {1} with {2}")
  @CsvSource({
    "GET, /api-keys, api-keys:read",
    "GET, /api-keys, ledgers:read",
    "GET, /api-keys, api-keys:write",
    "POST, /ledgers/filter, ledgers:read",
    "DELETE, /ledgers/ldg_1, ledgers:read",
    "DELETE, /ledgers/ldg_1, ledgers:*",
    "GET, /balance-monitors, ledgers:read",
    "GET, /unknown-thing, *:*",
    "POST, /ledgers/f%69lter, ledgers:read",
  })
  void aJwtAndAnApiKeyWithEqualScopesGetTheSameDecision(String method, String path, String scope) {
    String owner = "owner_" + UUID.randomUUID();
    String key = createKey(master, owner, List.of(scope)).statusCode(201).extract().path("key");
    String viaScope = scoped(owner, "ledger:" + scope);
    String viaClaim =
        IDP.token(owner)
            .claim("ledger.tenant_id", tenant)
            .claim("permissions", List.of(scope))
            .sign();

    ExtractableResponse<Response> expected = call(withKey(key), method, path);
    for (String token : List.of(viaScope, viaClaim)) {
      ExtractableResponse<Response> actual = call(bearer(token), method, path);
      assertThat(actual.statusCode()).as(token).isEqualTo(expected.statusCode());
      if (expected.statusCode() >= 400) {
        String actualCode = actual.path("error_detail.code");
        String expectedCode = expected.path("error_detail.code");
        assertThat(actualCode).isEqualTo(expectedCode);
      }
    }
  }

  @Test
  void scpListsAreReadAndNonLedgerScopesIgnored() {
    String token =
        IDP.token("user-scp")
            .claim("ledger.tenant_id", tenant)
            .claim("scp", List.of("openid", "profile", "ledger:api-keys:read"))
            .sign();
    String foreignOnly =
        IDP.token("user-scp")
            .claim("ledger.tenant_id", tenant)
            .claim("scope", "openid api-keys:read")
            .sign();

    bearer(token).get("/api-keys").then().statusCode(200);
    assertError(bearer(foreignOnly).get("/api-keys").then(), 403, "AUTH_INSUFFICIENT_PERMISSIONS");
  }

  @Test
  void tenantAdminIsTheMasterKeyOwnerRequiredOnKeyManagement() {
    String admin = tenantAdmin("admin-1");

    assertError(bearer(admin).get("/api-keys").then(), 400, "APIKEY_OWNER_REQUIRED");
    assertError(
        createKey(bearer(admin), null, List.of("ledgers:read")), 400, "APIKEY_OWNER_REQUIRED");
    createKey(bearer(admin), "owner_t", List.of("*:*")).statusCode(201);
    bearer(admin).get("/api-keys?owner=owner_t").then().statusCode(200);
    // Every resource (07 §5).
    assertThat(bearer(admin).get("/balance-monitors").statusCode()).isNotIn(401, 403);
  }

  @Test
  void aScopedJwtManagesKeysOwnedByItsSubject() {
    String token =
        IDP.token("subject-7")
            .claim("ledger.tenant_id", tenant)
            .claim("scope", "ledger:api-keys:* ledger:ledgers:read")
            .expiresAt(Instant.now().plus(2, ChronoUnit.DAYS))
            .sign();

    createKey(bearer(token), null, List.of("ledgers:read"))
        .statusCode(201)
        .body("owner_id", equalTo("subject-7"));
    bearer(token).get("/api-keys").then().statusCode(200).body("owner_id", hasItem("subject-7"));
    assertError(
        createKey(bearer(token), null, List.of("balances:read")), 403, "AUTH_SCOPE_ESCALATION");
  }

  /** Ticket 04's parent-expiry cap: a key a JWT creates may not outlive the token. */
  @Test
  void aScopedJwtCannotMintAKeyThatOutlivesTheToken() {
    String shortLived = scoped("subject-8", "ledger:api-keys:*", "ledger:ledgers:read");

    assertError(
        createKey(bearer(shortLived), null, List.of("ledgers:read")), 400, "GEN_VALIDATION_ERROR");
  }

  @Test
  void tokensWithoutExpiryOrForAnotherAudienceAre401InvalidBearerToken() {
    String noExpiry = tenantAdminToken("user-y").withoutExpiry().sign();
    String otherAudience = tenantAdminToken("user-y").audience("someone-else").sign();
    String noAudience = tenantAdminToken("user-y").withoutAudience().sign();

    for (String token : List.of(noExpiry, otherAudience, noAudience)) {
      assertError(bearer(token).get("/test-probe/tenant").then(), 401, "AUTH_INVALID_BEARER_TOKEN");
    }
    bearer(tenantAdminToken("user-y").sign()).get("/test-probe/tenant").then().statusCode(200);
  }

  @Test
  void platformAdminMayUseTheTenantApiButNothingTenantScopedWithoutATenant() {
    String platform = IDP.token("ops-1").claim("roles", List.of("platform_admin")).sign();

    bearer(platform).get("/admin/tenants").then().statusCode(200);
    bearer(platform).get("/admin/tenants/" + tenant).then().statusCode(200);
    assertError(bearer(platform).get("/api-keys").then(), 401, "AUTH_MISSING_PRINCIPAL");
    assertError(bearer(platform).get("/test-probe/tenant").then(), 401, "AUTH_MISSING_PRINCIPAL");
  }

  @Test
  void tenantJwtsCannotUseThePlatformApi() {
    assertError(
        bearer(tenantAdmin("admin-2")).get("/admin/tenants").then(),
        403,
        "AUTH_INSUFFICIENT_PERMISSIONS");
  }

  @Test
  void publicPathsStayReachableWithoutOrWithABadToken() {
    for (String path : List.of("/", "/health", "/actuator/health/liveness")) {
      given().port(port).get(path).then().statusCode(200);
      bearer("garbage").get(path).then().statusCode(200);
    }
  }

  // TestInjectAPIKeyToMetadata (JWT variant): "Valid JSON without meta_data creates it"
  @Test
  void postBodiesFromAJwtAreStampedWithItsSubject() {
    bearer(tenantAdmin("stamp-user"))
        .contentType(ContentType.JSON)
        .body(Map.of("name", "test"))
        .post("/test-probe/echo")
        .then()
        .statusCode(200)
        .body("name", equalTo("test"))
        .body("meta_data.JBLINK_GENERATED_BY", equalTo("stamp-user"));
  }

  // TestInjectAPIKeyToMetadata (JWT variant): "Valid JSON with existing meta_data updates it"
  @Test
  void existingMetaDataKeepsItsKeysAndGainsTheStamp() {
    bearer(tenantAdmin("stamp-user"))
        .contentType(ContentType.JSON)
        .body(Map.of("name", "test", "meta_data", Map.of("existing", "value")))
        .post("/test-probe/echo")
        .then()
        .statusCode(200)
        .body("meta_data.existing", equalTo("value"))
        .body("meta_data.JBLINK_GENERATED_BY", equalTo("stamp-user"));
  }

  // TestInjectAPIKeyToMetadata: "Non-POST request skips injection" and master keys never stamp
  @Test
  void masterKeyBodiesAreNotStamped() {
    withKey(master)
        .contentType(ContentType.JSON)
        .body(Map.of("name", "test"))
        .post("/test-probe/echo")
        .then()
        .statusCode(200)
        .body("meta_data", equalTo(null));
  }

  private String tenantAdmin(String subject) {
    return tenantAdminToken(subject).sign();
  }

  private LocalJwtIssuer.Token tenantAdminToken(String subject) {
    return IDP.token(subject)
        .claim("ledger.tenant_id", tenant)
        .claim("roles", List.of("tenant_admin"));
  }

  private String scoped(String subject, String... scopes) {
    return IDP.token(subject)
        .claim("ledger.tenant_id", tenant)
        .claim("scope", String.join(" ", scopes))
        .sign();
  }

  private ValidatableResponse createKey(String key, String owner, List<String> scopes) {
    return createKey(withKey(key), owner, scopes);
  }

  private static ValidatableResponse createKey(
      RequestSpecification spec,
      @org.jspecify.annotations.Nullable String owner,
      List<String> scopes) {
    Map<String, Object> body = new java.util.HashMap<>();
    body.put("name", "jwt-it");
    body.put("scopes", scopes);
    body.put("expires_at", TOMORROW);
    if (owner != null) {
      body.put("owner", owner);
    }
    return spec.contentType(ContentType.JSON).body(body).post("/api-keys").then();
  }

  private static ExtractableResponse<Response> call(
      RequestSpecification spec, String method, String path) {
    return spec.urlEncodingEnabled(false)
        .contentType(ContentType.JSON)
        .body("{}")
        .request(method, path)
        .then()
        .extract();
  }

  RequestSpecification bearer(String token) {
    return given().port(port).header("Authorization", "Bearer " + token);
  }

  RequestSpecification withKey(String key) {
    return given().port(port).header("X-Jblink-Key", key);
  }

  RequestSpecification asPlatformKey() {
    return given().port(port).header("X-Platform-Key", PLATFORM_KEY);
  }

  private static void assertError(ValidatableResponse response, int status, String code) {
    response
        .statusCode(status)
        .contentType(ContentType.JSON)
        .body("error_detail.code", equalTo(code))
        .body("error", equalTo(response.extract().path("error_detail.message")));
  }
}
