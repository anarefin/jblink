package com.jblink.ledger;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;

import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import io.restassured.http.ContentType;
import io.restassured.specification.RequestSpecification;
import java.util.Map;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;

/**
 * Items 7/10 (07 §10): a tenant {@code webhook_url} or a hook {@code url} pointing at a loopback,
 * private, link-local or metadata address, or not http(s), is refused when it is set, with the
 * production address policy. (Sends are checked again; see {@code WebhookSenderTest}.)
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "ledger.security.platform-admin-key=" + OutboundUrlGuardIT.PLATFORM_KEY,
      "ledger.tenancy.master-key-bcrypt-cost=4"
    })
@Import(LedgerContainersConfiguration.class)
class OutboundUrlGuardIT {

  static final String PLATFORM_KEY = "platform-it-key-outbound-guard-01";

  @LocalServerPort int port;

  @ParameterizedTest
  @ValueSource(
      strings = {
        "http://127.0.0.1:8080/hook",
        "http://localhost/hook",
        "http://169.254.169.254/latest/meta-data",
        "http://10.1.2.3/hook",
        "http://[::1]/hook",
        "ftp://example.com/hook",
        "http://user:pw@example.com/hook"
      })
  void aTenantWebhookUrlToANonPublicTargetIsRefused(String url) {
    admin()
        .body(Map.of("name", "guarded", "webhook_url", url))
        .post("/admin/tenants")
        .then()
        .statusCode(400)
        .body("error_detail.code", equalTo("GEN_VALIDATION_ERROR"));

    String tenant = TestTenants.create(port, PLATFORM_KEY).get("tenant_id");
    admin()
        .body(Map.of("webhook_url", url))
        .patch("/admin/tenants/" + tenant)
        .then()
        .statusCode(400)
        .body("error_detail.code", equalTo("GEN_VALIDATION_ERROR"));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "http://127.0.0.1:8080/hook",
        "http://169.254.169.254/latest/meta-data",
        "http://192.168.0.10/hook",
        "http://[fe80::1]/hook"
      })
  void aHookUrlToANonPublicTargetIsRefused(String url) {
    String master = TestTenants.create(port, PLATFORM_KEY).get("master_key");
    given()
        .port(port)
        .header("X-Jblink-Key", master)
        .contentType(ContentType.JSON)
        .body(Map.of("name", "h", "url", url, "type", "PRE_TRANSACTION"))
        .post("/hooks")
        .then()
        .statusCode(400)
        .body("code", equalTo("HOOK_INVALID"));
  }

  private RequestSpecification admin() {
    return given().port(port).header("X-Platform-Key", PLATFORM_KEY).contentType(ContentType.JSON);
  }
}
