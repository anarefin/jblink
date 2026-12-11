package com.jblink.ledger;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;

import com.jblink.ledger.service.TenantService;
import com.jblink.ledger.service.model.NewTenant;
import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import io.restassured.http.ContentType;
import io.restassured.response.ExtractableResponse;
import io.restassured.response.Response;
import io.restassured.specification.RequestSpecification;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;

/**
 * Jledger 19 (D-119.1): with {@code ledger.security.auth-mode=gateway} the whole chain trusts the
 * gateway's headers. No credential is verified, tenant isolation still holds, the scope table still
 * judges non-admin callers, and the gateway secret is required when configured.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "ledger.security.auth-mode=gateway",
      "ledger.security.gateway-shared-secret=" + GatewayAuthModeIT.SECRET,
      "ledger.security.platform-admin-key=" + GatewayAuthModeIT.PLATFORM_KEY,
      "ledger.tenancy.master-key-bcrypt-cost=4"
    })
@Import(LedgerContainersConfiguration.class)
class GatewayAuthModeIT {

  static final String SECRET = "gateway-shared-secret-for-it";
  static final String PLATFORM_KEY = "platform-key-for-gateway-it";

  @LocalServerPort int port;
  @Autowired TenantService tenants;

  @Test
  void aTenantAdminCallerWorksWithoutAnyCredential() {
    String tenant = tenant();

    ExtractableResponse<Response> created =
        gateway(tenant, "tenant_admin", null)
            .body(Map.of("name", "ops"))
            .post("/ledgers")
            .then()
            .extract();

    assertThat(created.statusCode()).isEqualTo(201);
    String ledger = created.path("ledger_id");
    assertThat(gateway(tenant, "tenant_admin", null).get("/ledgers/" + ledger).statusCode())
        .isEqualTo(200);
  }

  @Test
  void tenantsStayIsolated() {
    String owner = tenant();
    String other = tenant();
    String ledger =
        gateway(owner, "tenant_admin", null)
            .body(Map.of("name", "ops"))
            .post("/ledgers")
            .then()
            .extract()
            .path("ledger_id");

    assertThat(gateway(other, "tenant_admin", null).get("/ledgers/" + ledger).statusCode())
        .isEqualTo(404);
  }

  @Test
  void aScopedCallerIsJudgedByTheScopeTable() {
    String tenant = tenant();

    assertThat(gateway(tenant, null, "ledgers:read").get("/ledgers").statusCode()).isEqualTo(200);
    assertThat(
            gateway(tenant, null, "ledgers:read")
                .body(Map.of("name", "ops"))
                .post("/ledgers")
                .statusCode())
        .isEqualTo(403);
  }

  @Test
  void requestsWithoutTheGatewaySecretOrTenantAreRefused() {
    String tenant = tenant();

    Response noSecret =
        given()
            .port(port)
            .header("X-Jblink-Tenant", tenant)
            .header("X-Jblink-Roles", "tenant_admin")
            .get("/ledgers");
    assertThat(noSecret.statusCode()).isEqualTo(401);

    Response noTenant =
        given().port(port).header("X-Jblink-Gateway-Secret", SECRET).get("/ledgers");
    assertThat(noTenant.statusCode()).isEqualTo(401);

    Response unknown = gateway("tnt_" + UUID.randomUUID(), "tenant_admin", null).get("/ledgers");
    assertThat(unknown.statusCode()).isEqualTo(401);
    assertThat(unknown.<String>path("error_detail.code")).isEqualTo("AUTH_MISSING_PRINCIPAL");
  }

  @Test
  void aMasterKeyIsNotHonouredInGatewayMode() {
    String masterKey =
        tenants.create(NewTenant.named("gw-mk-" + UUID.randomUUID(), null)).masterKey();

    Response response =
        given()
            .port(port)
            .header("X-Jblink-Gateway-Secret", SECRET)
            .header("X-Jblink-Key", masterKey)
            .get("/ledgers");

    assertThat(response.statusCode()).isEqualTo(401);
  }

  @Test
  void thePlatformAdminReachesTheAdminApi() {
    Response byRole =
        given()
            .port(port)
            .header("X-Jblink-Gateway-Secret", SECRET)
            .header("X-Jblink-Roles", "platform_admin")
            .get("/admin/tenants");
    assertThat(byRole.statusCode()).isEqualTo(200);

    Response byKey =
        given()
            .port(port)
            .header("X-Jblink-Gateway-Secret", SECRET)
            .header("X-Platform-Key", PLATFORM_KEY)
            .get("/admin/tenants");
    // Not honoured in gateway mode: the gateway authenticates platform admins.
    assertThat(byKey.statusCode()).isEqualTo(401);

    Response tenantCaller = gateway(tenant(), "tenant_admin", null).get("/admin/tenants");
    assertThat(tenantCaller.statusCode()).isEqualTo(403);
  }

  private String tenant() {
    return tenants.create(NewTenant.named("gw-" + UUID.randomUUID(), null)).tenant().tenantId();
  }

  private RequestSpecification gateway(
      String tenant, @Nullable String roles, @Nullable String scopes) {
    RequestSpecification spec =
        given()
            .port(port)
            .contentType(ContentType.JSON)
            .header("X-Jblink-Gateway-Secret", SECRET)
            .header("X-Jblink-Tenant", tenant)
            .header("X-Jblink-Subject", "it-caller");
    if (roles != null) {
      spec = spec.header("X-Jblink-Roles", roles);
    }
    if (scopes != null) {
      spec = spec.header("X-Jblink-Scopes", scopes);
    }
    return spec;
  }
}
