package com.jblink.ledger;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.equalTo;

import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import com.jblink.ledger.testsupport.LocalJwtIssuer;
import io.restassured.http.ContentType;
import io.restassured.response.ValidatableResponse;
import io.restassured.specification.RequestSpecification;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Ticket 12 over HTTP: bearer JWTs from a locally served JWK set (07 §1, §4.2, §5; 10 §4). The
 * tenant comes from the {@code ledger.tenant_id} claim, scopes map onto the API-key scope table,
 * and {@code tenant_admin} / {@code platform_admin} grant master-key and platform rights.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "ledger.security.platform-admin-key=" + JwtAuthIT.PLATFORM_KEY,
      "ledger.tenancy.master-key-bcrypt-cost=4"
    })
@Import(LedgerContainersConfiguration.class)
class JwtAuthIT {

  static final String PLATFORM_KEY = "platform-it-key-jwt-0123456789";
  static final LocalJwtIssuer IDP = LocalJwtIssuer.shared();

  @DynamicPropertySource
  static void jwt(DynamicPropertyRegistry registry) {
    registry.add("spring.security.oauth2.resourceserver.jwt.issuer-uri", IDP::issuer);
    registry.add("spring.security.oauth2.resourceserver.jwt.jwk-set-uri", IDP::jwkSetUri);
  }

  @LocalServerPort int port;

  String tenant;
  String master;

  @BeforeEach
  void tenant() {
    ValidatableResponse r =
        given()
            .port(port)
            .header("X-Platform-Key", PLATFORM_KEY)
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
    String token =
        IDP.token("user-1")
            .claim("ledger.tenant_id", tenant)
            .claim("roles", java.util.List.of("tenant_admin"))
            .sign();

    bearer(token)
        .get("/test-probe/tenant")
        .then()
        .statusCode(200)
        .body("context", equalTo(tenant))
        .body("db_setting", equalTo(tenant))
        .body("general_ledgers", contains("general_ledger_id:" + tenant));
  }

  RequestSpecification bearer(String token) {
    return given().port(port).header("Authorization", "Bearer " + token);
  }
}
