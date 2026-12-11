package com.jblink.ledger;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.nullValue;
import static org.hamcrest.Matchers.startsWith;

import com.jblink.ledger.testsupport.LedgerContainers;
import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import io.restassured.http.ContentType;
import io.restassured.response.ValidatableResponse;
import io.restassured.specification.RequestSpecification;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;

/**
 * Jledger 12 (D-112.1, D-112.2) over HTTP: {@code POST /admin/self-recon/run} runs the
 * self-reconciliation now for the caller's tenant (master key or {@code tenant_admin} token), or
 * for {@code ?tenant=} when the platform admin calls. API keys get 403 whatever their scopes.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "ledger.security.platform-admin-key=" + AdminSelfReconIT.PLATFORM_KEY,
      "ledger.tenancy.master-key-bcrypt-cost=4"
    })
@Import(LedgerContainersConfiguration.class)
class AdminSelfReconIT {

  static final String PLATFORM_KEY = "platform-it-key-self-recon-01";
  static final String RUN = "/admin/self-recon/run";

  @LocalServerPort int port;

  String tenant;
  String master;
  String balance;

  @BeforeEach
  void tenantWithABalance() {
    var created =
        asAdmin()
            .contentType(ContentType.JSON)
            .body(Map.of("name", "self-recon-" + UUID.randomUUID()))
            .post("/admin/tenants")
            .then()
            .statusCode(201)
            .extract();
    master = created.path("master_key");
    tenant = created.path("tenant_id");
    String ledger =
        json(master)
            .body(Map.of("name", "recon"))
            .post("/ledgers")
            .then()
            .statusCode(201)
            .extract()
            .path("ledger_id");
    balance =
        json(master)
            .body(Map.of("ledger_id", ledger, "currency", "USD"))
            .post("/balances")
            .then()
            .statusCode(201)
            .extract()
            .path("balance_id");
    json(master)
        .body(
            Map.of(
                "precise_amount",
                1250,
                "precision",
                100,
                "reference",
                "ref_" + UUID.randomUUID(),
                "currency",
                "USD",
                "description",
                "fund",
                "source",
                "@World",
                "destination",
                balance,
                "allow_overdraft",
                true,
                "skip_queue",
                true))
        .post("/transactions")
        .then()
        .statusCode(201);
  }

  @Test
  void theMasterKeyRunsItsOwnTenantAndGetsACleanResult() {
    json(master)
        .post(RUN)
        .then()
        .statusCode(200)
        .contentType(ContentType.JSON)
        .body("run_id", startsWith("sr_"))
        .body("tenant_id", equalTo(tenant))
        .body("trigger", equalTo("manual"))
        .body("scheduled_for", nullValue())
        .body("clean", equalTo(true))
        .body("balances_checked", equalTo(2))
        .body("drifting_balances", equalTo(0))
        .body("drifts.size()", equalTo(0));

    json(master)
        .get("/events?type=ledger.self_recon.completed")
        .then()
        .statusCode(200)
        .body("events.size()", equalTo(1));
  }

  @Test
  void aDriftedBalanceIsReportedWithItsAmounts() throws SQLException {
    try (Connection c = LedgerContainers.superuserConnection()) {
      try (Statement s = c.createStatement()) {
        s.execute("SET session_replication_role = replica");
      }
      try (PreparedStatement ps =
          c.prepareStatement(
              "UPDATE ledger.balances SET credit_balance = credit_balance + 5,"
                  + " balance = balance + 5 WHERE balance_id = ?")) {
        ps.setString(1, balance);
        assertThat(ps.executeUpdate()).isOne();
      }
    }

    asAdmin()
        .post(RUN + "?tenant=" + tenant)
        .then()
        .statusCode(200)
        .body("tenant_id", equalTo(tenant))
        .body("clean", equalTo(false))
        .body("drifting_balances", equalTo(1))
        .body("drifts[0].balance_id", equalTo(balance))
        .body("drifts[0].fields.credit_balance.stored", equalTo("1255"))
        .body("drifts[0].fields.credit_balance.recomputed", equalTo("1250"))
        .body("drifts[0].fields.balance.stored", equalTo("1255"));

    json(master)
        .get("/events?type=ledger.self_recon.drift")
        .then()
        .statusCode(200)
        .body("events.size()", equalTo(1))
        .body("events[0].payload.drifts[0].balance_id", equalTo(balance));
  }

  @Test
  void callersOtherThanTheTenantAdminOrPlatformAdminAreRefused() {
    String apiKey =
        json(master)
            .body(
                Map.of(
                    "name",
                    "all-scopes",
                    "owner",
                    "owner_1",
                    "scopes",
                    List.of("*:*"),
                    "expires_at",
                    Instant.now().plus(1, ChronoUnit.DAYS).toString()))
            .post("/api-keys")
            .then()
            .statusCode(201)
            .extract()
            .path("key");

    assertError(json(apiKey).post(RUN).then(), 403, "AUTH_INSUFFICIENT_PERMISSIONS");
    assertError(given().port(port).post(RUN).then(), 401, "AUTH_MISSING_API_KEY");
    assertError(
        json(master).post(RUN + "?tenant=tnt_someone_else").then(),
        403,
        "AUTH_INSUFFICIENT_PERMISSIONS");
  }

  @Test
  void thePlatformAdminMustNameAnExistingTenant() {
    assertError(asAdmin().post(RUN).then(), 400, "GEN_VALIDATION_ERROR");
    assertError(asAdmin().post(RUN + "?tenant=tnt_missing").then(), 404, "TENANT_NOT_FOUND");
  }

  private RequestSpecification asAdmin() {
    return given().port(port).header("X-Platform-Key", PLATFORM_KEY);
  }

  private RequestSpecification json(String key) {
    return given().port(port).header("X-Jblink-Key", key).contentType(ContentType.JSON);
  }

  private static void assertError(ValidatableResponse response, int status, String code) {
    response
        .statusCode(status)
        .contentType(ContentType.JSON)
        .body("error_detail.code", equalTo(code));
  }
}
