package com.jblink.ledger;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasKey;
import static org.hamcrest.Matchers.matchesPattern;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.notNullValue;

import com.jblink.ledger.testsupport.LedgerContainers;
import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import io.restassured.http.ContentType;
import io.restassured.response.ValidatableResponse;
import io.restassured.specification.RequestSpecification;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;

/**
 * Ticket 04 over HTTP against PostgreSQL and Redis (07 §4.3, 05 §12). Ports Jblink {@code
 * api/apikeys_http_test.go} and the API-key cases of {@code api/middleware/auth_test.go}.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "ledger.security.platform-admin-key=" + ApiKeysIT.PLATFORM_KEY,
      "ledger.tenancy.master-key-bcrypt-cost=4"
    })
@Import(LedgerContainersConfiguration.class)
@ExtendWith(OutputCaptureExtension.class)
class ApiKeysIT {

  static final String PLATFORM_KEY = "platform-it-key-apikeys-0123";
  static final String UUID_V7 =
      "[0-9a-f]{8}-[0-9a-f]{4}-7[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}";
  static final String TOMORROW = Instant.now().plus(1, ChronoUnit.DAYS).toString();

  @LocalServerPort int port;
  @Autowired RedissonClient redis;

  String tenant;
  String master;
  String owner;

  @BeforeEach
  void tenant() {
    ValidatableResponse r =
        given()
            .port(port)
            .header("X-Platform-Key", PLATFORM_KEY)
            .contentType(ContentType.JSON)
            .body(Map.of("name", "keys-" + UUID.randomUUID()))
            .post("/admin/tenants")
            .then()
            .statusCode(201);
    tenant = r.extract().path("tenant_id");
    master = r.extract().path("master_key");
    owner = "owner_" + UUID.randomUUID();
  }

  // TestCreateAPIKeyHTTP: Master key creates for any owner
  @Test
  void theMasterKeyCreatesAKeyAndSeesItsPlaintextOnlyOnce() {
    ValidatableResponse created =
        create(master, owner, List.of("ledgers:read"), TOMORROW)
            .statusCode(201)
            .body("api_key_id", matchesPattern("api_key_" + UUID_V7))
            .body("key", matchesPattern("[A-Za-z0-9_-]{43}"))
            .body("name", equalTo("ci"))
            .body("owner_id", equalTo(owner))
            .body("scopes", contains("ledgers:read"))
            .body("is_revoked", equalTo(false))
            .body("expires_at", matchesPattern(".*Z"))
            .body("created_at", matchesPattern(".*Z"));
    String id = created.extract().path("api_key_id");

    // TestListAPIKeysHTTP: Master lists keys for owner
    withKey(master)
        .get("/api-keys?owner=" + owner)
        .then()
        .statusCode(200)
        .body("api_key_id", contains(id))
        .body("[0]", not(hasKey("key")))
        .body("[0]", not(hasKey("key_hash")));
  }

  // TestCreateAPIKeyHTTP: Missing required fields
  @Test
  void missingRequiredFieldsAre400() {
    assertError(
        withKey(master)
            .contentType(ContentType.JSON)
            .body(Map.of("name", "incomplete"))
            .post("/api-keys")
            .then(),
        400,
        "GEN_VALIDATION_ERROR");
  }

  // TestListAPIKeysHTTP: Master without owner is rejected
  @Test
  void theMasterKeyMustNameAnOwner() {
    assertError(
        create(master, null, List.of("ledgers:read"), TOMORROW), 400, "APIKEY_OWNER_REQUIRED");
    assertError(withKey(master).get("/api-keys").then(), 400, "APIKEY_OWNER_REQUIRED");
    assertError(withKey(master).delete("/api-keys/api_key_x").then(), 400, "APIKEY_OWNER_REQUIRED");
  }

  // TestListAPIKeysHTTP: Non-master lists own keys
  @Test
  void anApiKeyAuthenticatesBindsItsTenantAndManagesItsOwnOwner() {
    String key = newKey(owner, List.of("api-keys:*", "ledgers:read"));

    withKey(key).get("/api-keys").then().statusCode(200).body("owner_id", contains(owner));
    String child =
        create(key, null, List.of("ledgers:read"), TOMORROW)
            .statusCode(201)
            .body("owner_id", equalTo(owner))
            .extract()
            .path("api_key_id");
    withKey(key).delete("/api-keys/" + child).then().statusCode(204);
  }

  // TestCreateAPIKeyHTTP: Non-master cannot escalate scopes
  @Test
  void anApiKeyCannotGrantBroaderScopes() {
    String key = newKey(owner, List.of("api-keys:write", "ledgers:read"));
    assertError(
        create(key, owner, List.of("transactions:write"), TOMORROW), 403, "AUTH_SCOPE_ESCALATION");
  }

  // TestCreateAPIKeyHTTP, TestListAPIKeysHTTP, TestRevokeAPIKeyHTTP: another owner
  @Test
  void anApiKeyCannotManageAnotherOwnersKeys() {
    String key = newKey(owner, List.of("api-keys:*", "ledgers:read"));
    String othersKeyId = keyId(newKey("owner_other", List.of("ledgers:read")));

    assertError(
        create(key, "owner_other", List.of("ledgers:read"), TOMORROW),
        403,
        "AUTH_CROSS_OWNER_ACCESS");
    assertError(
        withKey(key).get("/api-keys?owner=owner_other").then(), 403, "AUTH_CROSS_OWNER_ACCESS");
    assertError(
        withKey(key).delete("/api-keys/" + othersKeyId).then(), 403, "AUTH_CROSS_OWNER_ACCESS");
    withKey(master).get("/api-keys?owner=owner_other").then().body("is_revoked", contains(false));
  }

  // TestRevokeAPIKeyHTTP: Master revokes existing key; the cached key stops working at once
  @Test
  void aRevokedKeyStopsWorkingImmediately() {
    String key = newKey(owner, List.of("api-keys:read"));
    String id = keyId(key);
    withKey(key).get("/api-keys").then().statusCode(200);
    assertThat(cached(key)).isNotNull();

    withKey(master).delete("/api-keys/" + id + "?owner=" + owner).then().statusCode(204);

    assertError(withKey(key).get("/api-keys").then(), 401, "AUTH_INVALID_API_KEY");
    withKey(master)
        .get("/api-keys?owner=" + owner)
        .then()
        .body("is_revoked", contains(true))
        .body("revoked_at[0]", notNullValue());
  }

  // TestRevokeAPIKeyHTTP: Nonexistent key
  @Test
  void anUnknownKeyIdIs404() {
    assertError(
        withKey(master).delete("/api-keys/api_key_nonexistent?owner=" + owner).then(),
        404,
        "APIKEY_NOT_FOUND");
  }

  // auth_test.go: Invalid / Expired / Revoked API key, Insufficient permissions
  @Test
  void badKeysGetJblinkStyleAuthErrors() {
    String expired = newKey(owner, List.of("ledgers:read"));
    superuser(
        "UPDATE ledger.api_keys SET expires_at = now() - interval '5 seconds'"
            + " WHERE key_prefix = ? RETURNING api_key_id",
        expired.substring(0, 16));
    String readOnly = newKey(owner, List.of("ledgers:read"));

    assertError(withKey(expired).get("/ledgers").then(), 401, "AUTH_EXPIRED_API_KEY");
    assertError(
        withKey("not-a-real-key-at-all").get("/ledgers").then(), 401, "AUTH_INVALID_API_KEY");
    assertError(withKey(readOnly).get("/api-keys").then(), 403, "AUTH_INSUFFICIENT_PERMISSIONS");
    assertError(withKey(readOnly).get("/unknown").then(), 403, "AUTH_UNKNOWN_RESOURCE");
    // Jledger 03: a removed route is 404 to every caller, not an unknown resource.
    assertError(withKey(readOnly).get("/hooks").then(), 404, "GEN_NOT_FOUND");
  }

  // Security review: tenant suspension applies to API keys, cached or not (07 §1)
  @Test
  void suspendingTheTenantLocksOutItsApiKeysIncludingCachedOnes() {
    String cachedKey = newKey(owner, List.of("api-keys:read"));
    String freshKey = newKey(owner, List.of("api-keys:read"));
    withKey(cachedKey).get("/api-keys").then().statusCode(200);
    assertThat(cached(cachedKey)).isNotNull();

    setStatus("SUSPENDED");

    assertError(withKey(cachedKey).get("/api-keys").then(), 403, "TENANT_SUSPENDED");
    assertError(withKey(freshKey).get("/api-keys").then(), 403, "TENANT_SUSPENDED");

    setStatus("ACTIVE");

    withKey(cachedKey).get("/api-keys").then().statusCode(200);
    withKey(freshKey).get("/api-keys").then().statusCode(200);
  }

  // Security review: a child key never outlives the key that created it
  @Test
  void aChildKeyCannotOutliveItsParentOrBeBornExpired() {
    String parentExpiry = Instant.now().plus(1, ChronoUnit.HOURS).toString();
    String parent = newKey(owner, List.of("api-keys:*", "ledgers:read"), parentExpiry);

    assertError(
        create(parent, null, List.of("ledgers:read"), TOMORROW), 400, "GEN_VALIDATION_ERROR");
    create(parent, null, List.of("ledgers:read"), parentExpiry).statusCode(201);
    assertError(
        create(master, owner, List.of("ledgers:read"), Instant.now().minusSeconds(5).toString()),
        400,
        "GEN_VALIDATION_ERROR");
  }

  private void setStatus(String status) {
    given()
        .port(port)
        .header("X-Platform-Key", PLATFORM_KEY)
        .contentType(ContentType.JSON)
        .body(Map.of("status", status))
        .patch("/admin/tenants/" + tenant)
        .then()
        .statusCode(200);
  }

  @Test
  void anotherTenantNeverSeesTheKeys() {
    newKey(owner, List.of("ledgers:read"));
    ValidatableResponse other =
        given()
            .port(port)
            .header("X-Platform-Key", PLATFORM_KEY)
            .contentType(ContentType.JSON)
            .body(Map.of("name", "other-" + UUID.randomUUID()))
            .post("/admin/tenants")
            .then()
            .statusCode(201);
    String otherMaster = other.extract().path("master_key");

    withKey(otherMaster).get("/api-keys?owner=" + owner).then().statusCode(200).body("$", empty());
  }

  @Test
  void theCacheHoldsNoSecretAndUseIsRecorded() {
    String key = newKey(owner, List.of("api-keys:read"));
    withKey(key).get("/api-keys").then().statusCode(200);

    String entry = cached(key);
    String hash =
        superuser(
            "SELECT key_hash FROM ledger.api_keys WHERE key_prefix = ?", key.substring(0, 16));
    assertThat(entry).contains(keyId(key)).doesNotContain(key).doesNotContain(hash);
    long ttl = redis.getBucket("ledger:apikey:" + key.substring(0, 16)).remainTimeToLive();
    assertThat(ttl).isPositive().isLessThanOrEqualTo(Duration.ofMinutes(5).toMillis());

    await()
        .atMost(Duration.ofSeconds(5))
        .until(() ->
            superuser(
                    "SELECT last_used_at::text FROM ledger.api_keys WHERE key_prefix = ?",
                    key.substring(0, 16))
                != null);
  }

  // 07 §11
  @Test
  void keyLifecycleAndAuthFailuresAreAuditedWithoutSecrets(CapturedOutput output) {
    String key = newKey(owner, List.of("ledgers:read"));
    String id = keyId(key);
    withKey(key).get("/api-keys").then().statusCode(403);
    withKey(key + "x").get("/ledgers").then().statusCode(401);
    withKey(master).delete("/api-keys/" + id + "?owner=" + owner).then().statusCode(204);
    String hash = superuser("SELECT key_hash FROM ledger.api_keys WHERE api_key_id = ?", id);

    assertThat(output.getAll())
        .contains("audit event=api_key_created")
        .contains("audit event=api_key_revoked")
        .contains("code=AUTH_INSUFFICIENT_PERMISSIONS")
        .contains("code=AUTH_INVALID_API_KEY")
        .doesNotContain(key)
        .doesNotContain(hash)
        .doesNotContain(master);
  }

  private String newKey(String keyOwner, List<String> scopes) {
    return newKey(keyOwner, scopes, TOMORROW);
  }

  private String newKey(String keyOwner, List<String> scopes, String expiresAt) {
    return create(master, keyOwner, scopes, expiresAt).statusCode(201).extract().path("key");
  }

  private String keyId(String key) {
    String id =
        superuser(
            "SELECT api_key_id FROM ledger.api_keys WHERE key_prefix = ?", key.substring(0, 16));
    assertThat(id).isNotNull();
    return id;
  }

  private @Nullable String cached(String key) {
    return redis
        .<String>getBucket("ledger:apikey:" + key.substring(0, 16), StringCodec.INSTANCE)
        .get();
  }

  private ValidatableResponse create(
      String key, @Nullable String keyOwner, List<String> scopes, String expiresAt) {
    Map<String, Object> body = new java.util.HashMap<>();
    body.put("name", "ci");
    body.put("scopes", scopes);
    body.put("expires_at", expiresAt);
    if (keyOwner != null) {
      body.put("owner", keyOwner);
    }
    return withKey(key).contentType(ContentType.JSON).body(body).post("/api-keys").then();
  }

  private RequestSpecification withKey(String key) {
    return given().port(port).header("X-Jblink-Key", key);
  }

  private static @Nullable String superuser(String sql, String arg) {
    try (Connection c = LedgerContainers.superuserConnection();
        PreparedStatement ps = c.prepareStatement(sql)) {
      ps.setString(1, arg);
      try (ResultSet rs = ps.executeQuery()) {
        return rs.next() ? rs.getString(1) : null;
      }
    } catch (SQLException e) {
      throw new IllegalStateException(e);
    }
  }

  private static void assertError(ValidatableResponse response, int status, String code) {
    response
        .statusCode(status)
        .contentType(ContentType.JSON)
        .body("error_detail.code", equalTo(code))
        .body("error", equalTo(response.extract().path("error_detail.message")));
  }
}
