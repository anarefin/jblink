package com.jblink.ledger;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;

import com.jblink.ledger.service.TenantService;
import com.jblink.ledger.service.model.CreatedTenant;
import com.jblink.ledger.service.model.NewTenant;
import com.jblink.ledger.testsupport.LedgerContainers;
import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import com.jblink.ledger.testsupport.LocalJwtIssuer;
import io.restassured.http.ContentType;
import io.restassured.response.ExtractableResponse;
import io.restassured.response.Response;
import io.restassured.specification.RequestSpecification;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.redisson.api.RedissonClient;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Ticket 12: distributed Bucket4j rate limits over two application instances sharing one Redis (07
 * §3, §6; 09 §1). The global limit is a burst of {@value #BURST} with a refill so slow that no
 * token comes back during a test. Ports Jblink {@code TestRateLimitMiddleware}.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "ledger.rate-limit.burst=" + RateLimitIT.BURST,
      "ledger.rate-limit.rps=" + RateLimitIT.RPS,
      "ledger.tenancy.master-key-bcrypt-cost=4"
    })
@Import(LedgerContainersConfiguration.class)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class RateLimitIT {

  static final int BURST = 4;
  static final String RPS = "0.01";
  static final LocalJwtIssuer IDP = LocalJwtIssuer.shared();

  @DynamicPropertySource
  static void jwt(DynamicPropertyRegistry registry) {
    registry.add("spring.security.oauth2.resourceserver.jwt.issuer-uri", IDP::issuer);
    registry.add("spring.security.oauth2.resourceserver.jwt.jwk-set-uri", IDP::jwkSetUri);
    registry.add(
        "spring.security.oauth2.resourceserver.jwt.audiences", () -> LocalJwtIssuer.AUDIENCE);
  }

  @LocalServerPort int port;
  @Autowired TenantService tenants;
  @Autowired RedissonClient redis;

  ConfigurableApplicationContext second;
  int secondPort;

  @BeforeAll
  void startASecondInstance() {
    List<String> args =
        new ArrayList<>(
            List.of(
                "--server.port=0",
                "--spring.datasource.url=" + LedgerContainers.jdbcUrl(),
                "--spring.datasource.username=" + LedgerContainers.APP_USER,
                "--spring.datasource.password=" + LedgerContainers.APP_PASSWORD,
                "--spring.datasource.hikari.minimum-idle=1",
                "--spring.datasource.hikari.maximum-pool-size=4",
                "--ledger.datasource.admin.username=" + LedgerContainers.ADMIN_USER,
                "--ledger.datasource.admin.password=" + LedgerContainers.ADMIN_PASSWORD,
                "--ledger.datasource.admin.maximum-pool-size=2",
                "--spring.data.redis.url=" + LedgerContainers.redisUrl(),
                "--spring.security.oauth2.resourceserver.jwt.issuer-uri=" + IDP.issuer(),
                "--spring.security.oauth2.resourceserver.jwt.jwk-set-uri=" + IDP.jwkSetUri(),
                "--spring.security.oauth2.resourceserver.jwt.audiences=" + LocalJwtIssuer.AUDIENCE,
                "--ledger.rate-limit.burst=" + BURST,
                "--ledger.rate-limit.rps=" + RPS,
                "--ledger.tenancy.master-key-bcrypt-cost=4"));
    second = SpringApplication.run(LedgerApplication.class, args.toArray(String[]::new));
    secondPort = Integer.parseInt(second.getEnvironment().getProperty("local.server.port", "0"));
  }

  @AfterAll
  void stopTheSecondInstance() {
    if (second != null) {
      second.close();
    }
  }

  @Test
  void aCredentialsBurstIsSharedByBothInstancesThen429WithRetryAfter() {
    String master = tenant(Map.of()).masterKey();

    for (int i = 0; i < BURST; i++) {
      assertThat(probe(i % 2 == 0 ? port : secondPort, master).statusCode()).isEqualTo(200);
    }
    for (int instance : List.of(port, secondPort)) {
      ExtractableResponse<Response> limited = probe(instance, master);
      assertThat(limited.statusCode()).isEqualTo(429);
      assertThat(limited.contentType()).startsWith("application/json");
      assertThat(limited.<String>path("error_detail.code")).isEqualTo("GEN_RATE_LIMITED");
      assertThat(limited.<String>path("error")).isEqualTo(limited.path("error_detail.message"));
      assertThat(Long.parseLong(limited.header("Retry-After"))).isPositive();
    }
  }

  @Test
  void oneTenantOrKeyNeverConsumesAnothersCapacity() {
    CreatedTenant a = tenant(Map.of());
    CreatedTenant b = tenant(Map.of());
    String keyOfA =
        withKey(port, a.masterKey())
            .contentType(ContentType.JSON)
            .body(
                Map.of(
                    "name",
                    "rl",
                    "owner",
                    "owner_rl",
                    "scopes",
                    List.of("api-keys:read"),
                    "expires_at",
                    Instant.now().plus(1, ChronoUnit.DAYS).toString()))
            .post("/api-keys")
            .then()
            .statusCode(201)
            .extract()
            .path("key");
    exhaust(a.masterKey());
    assertThat(probe(port, a.masterKey()).statusCode()).isEqualTo(429);

    assertThat(probe(port, b.masterKey()).statusCode()).isEqualTo(200);
    assertThat(withKey(port, keyOfA).get("/api-keys").statusCode()).isEqualTo(200);
  }

  @Test
  void bearerCallersAreLimitedPerSubject() {
    CreatedTenant t = tenant(Map.of());
    String alice = tenantAdmin(t, "alice");
    String bob = tenantAdmin(t, "bob");

    for (int i = 0; i < BURST; i++) {
      assertThat(
              bearer(i % 2 == 0 ? port : secondPort, alice).get("/test-probe/tenant").statusCode())
          .isEqualTo(200);
    }
    assertThat(bearer(port, alice).get("/test-probe/tenant").statusCode()).isEqualTo(429);
    // Another token of the same subject shares the bucket; another subject does not.
    assertThat(bearer(secondPort, tenantAdmin(t, "alice")).get("/test-probe/tenant").statusCode())
        .isEqualTo(429);
    assertThat(bearer(port, bob).get("/test-probe/tenant").statusCode()).isEqualTo(200);
  }

  @Test
  void aTenantsOwnSettingsOverrideTheGlobalLimit() {
    String master = tenant(Map.of("rate_limit", Map.of("burst", 2, "rps", RPS))).masterKey();

    assertThat(probe(port, master).statusCode()).isEqualTo(200);
    assertThat(probe(secondPort, master).statusCode()).isEqualTo(200);
    assertThat(probe(port, master).statusCode()).isEqualTo(429);
  }

  @Test
  void unauthenticatedRequestsAreLimitedByClientIpButHealthProbesNever() {
    redis.getKeys().deleteByPattern("ledger:ratelimit:ip:*");

    for (int i = 0; i < BURST; i++) {
      assertThat(given().port(i % 2 == 0 ? port : secondPort).get("/api-keys").statusCode())
          .isEqualTo(401);
    }
    given()
        .port(port)
        .get("/api-keys")
        .then()
        .statusCode(429)
        .body("error_detail.code", equalTo("GEN_RATE_LIMITED"));
    for (String path : List.of("/", "/health", "/actuator/health/liveness")) {
      given().port(secondPort).get(path).then().statusCode(200);
    }
    redis.getKeys().deleteByPattern("ledger:ratelimit:ip:*");
  }

  @Test
  void bucketsAreStoredUnderTheTenantsRedisPrefix() {
    CreatedTenant t = tenant(Map.of());
    probe(port, t.masterKey());

    String key = "ledger:" + t.tenant().tenantId() + ":ratelimit:master_key";
    assertThat(redis.getKeys().countExists(key)).isEqualTo(1);
    assertThat(redis.getKeys().remainTimeToLive(key)).isPositive();
  }

  private void exhaust(String master) {
    for (int i = 0; i < BURST; i++) {
      probe(port, master);
    }
  }

  private CreatedTenant tenant(Map<String, Object> settings) {
    return tenants.create(
        new NewTenant("rl-" + UUID.randomUUID(), null, null, null, Map.of(), settings));
  }

  private static String tenantAdmin(CreatedTenant t, String subject) {
    return IDP.token(subject)
        .claim("ledger.tenant_id", t.tenant().tenantId())
        .claim("roles", List.of("tenant_admin"))
        .sign();
  }

  private static ExtractableResponse<Response> probe(int instance, String master) {
    return withKey(instance, master).get("/test-probe/tenant").then().extract();
  }

  private static RequestSpecification withKey(int instance, String key) {
    return given().port(instance).header("X-Jblink-Key", key);
  }

  private static RequestSpecification bearer(int instance, String token) {
    return given().port(instance).header("Authorization", "Bearer " + token);
  }
}
