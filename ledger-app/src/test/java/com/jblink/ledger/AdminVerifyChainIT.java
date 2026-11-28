package com.jblink.ledger;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.nullValue;

import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.service.BalanceService;
import com.jblink.ledger.service.HashChainService;
import com.jblink.ledger.service.LedgerService;
import com.jblink.ledger.service.TenantService;
import com.jblink.ledger.service.TransactionService;
import com.jblink.ledger.service.model.CreatedTenant;
import com.jblink.ledger.service.model.NewBalance;
import com.jblink.ledger.service.model.NewLedger;
import com.jblink.ledger.service.model.NewTenant;
import com.jblink.ledger.service.model.NewTransaction;
import com.jblink.ledger.testsupport.LedgerContainers;
import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import io.restassured.http.ContentType;
import io.restassured.response.ValidatableResponse;
import io.restassured.specification.RequestSpecification;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;

/**
 * 03 §13, 07 §1: {@code GET /admin/verify-chain[?tenant=<id>]} gives the platform admin the same
 * report as the {@code verify-chain} command; tenant credentials are refused.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "ledger.security.platform-admin-key=" + AdminVerifyChainIT.PLATFORM_KEY,
      "ledger.tenancy.master-key-bcrypt-cost=4"
    })
@Import(LedgerContainersConfiguration.class)
class AdminVerifyChainIT {

  static final String PLATFORM_KEY = "platform-chain-key-0123456789";

  @LocalServerPort int port;
  @Autowired TenantService tenants;
  @Autowired LedgerService ledgers;
  @Autowired BalanceService balances;
  @Autowired TransactionService transactions;
  @Autowired HashChainService chain;

  @Test
  void thePlatformAdminGetsACleanReportThenTheFirstDivergence() throws SQLException {
    List<String> ids = new ArrayList<>();
    String tenant = sealedTenant(3, ids).tenant().tenantId();

    asAdmin()
        .get("/admin/verify-chain?tenant=" + tenant)
        .then()
        .statusCode(200)
        .contentType(ContentType.JSON)
        .body("verified", equalTo(true))
        .body("tenants.size()", equalTo(1))
        .body("tenants[0].tenant_id", equalTo(tenant))
        .body("tenants[0].verified", equalTo(true))
        .body("tenants[0].last_seq", equalTo(3))
        .body("tenants[0].broken_seq", nullValue());
    asAdmin()
        .get("/admin/verify-chain")
        .then()
        .statusCode(200)
        .body("tenants.tenant_id", hasItem(tenant));

    try (Connection c =
            DriverManager.getConnection(
                LedgerContainers.jdbcUrl(),
                LedgerContainers.ADMIN_USER,
                LedgerContainers.ADMIN_PASSWORD);
        PreparedStatement ps =
            c.prepareStatement(
                "UPDATE ledger.transactions SET chain_hash = repeat('b', 64)"
                    + " WHERE transaction_id = ?")) {
      ps.setString(1, ids.get(2));
      assertThat(ps.executeUpdate()).isOne();
    }

    asAdmin()
        .get("/admin/verify-chain?tenant=" + tenant)
        .then()
        .statusCode(200)
        .body("verified", equalTo(false))
        .body("tenants[0].tenant_id", equalTo(tenant))
        .body("tenants[0].verified", equalTo(false))
        .body("tenants[0].broken_seq", equalTo(3))
        .body("tenants[0].broken_transaction_id", equalTo(ids.get(2)))
        .body("tenants[0].last_seq", equalTo(2));
  }

  @Test
  void tenantCredentialsAreRefused() {
    CreatedTenant created = sealedTenant(1, new ArrayList<>());

    assertError(
        given()
            .port(port)
            .header("X-Jblink-Key", created.masterKey())
            .get("/admin/verify-chain")
            .then(),
        403,
        "AUTH_INSUFFICIENT_PERMISSIONS");
    assertError(given().port(port).get("/admin/verify-chain").then(), 401, "AUTH_MISSING_API_KEY");
  }

  @Test
  void anUnknownTenantIsNotFound() {
    assertError(
        asAdmin().get("/admin/verify-chain?tenant=tnt_missing").then(), 404, "TENANT_NOT_FOUND");
  }

  private CreatedTenant sealedTenant(int rows, List<String> ids) {
    CreatedTenant created = tenants.create(NewTenant.named("chain-admin", null));
    TenantContext.callAs(
        created.tenant().tenantId(),
        () -> {
          String ledger = ledgers.create(new NewLedger("chain", Map.of())).ledgerId();
          String balance =
              balances
                  .create(new NewBalance(ledger, "USD", null, 100L, null, false, "FIFO", Map.of()))
                  .balanceId();
          for (int i = 0; i < rows; i++) {
            ids.add(
                transactions
                    .record(
                        new NewTransaction(
                            BigDecimal.ONE,
                            null,
                            100,
                            "ref_" + UUID.randomUUID(),
                            "chain",
                            "USD",
                            "@World",
                            balance,
                            true,
                            BigDecimal.ZERO,
                            false,
                            false,
                            true,
                            null,
                            null,
                            null,
                            null,
                            Map.of()))
                    .transactionId());
          }
          assertThat(chain.seal(Instant.parse("2999-01-01T00:00:00Z"), 1000)).isEqualTo(rows);
          return null;
        });
    return created;
  }

  private RequestSpecification asAdmin() {
    return given().port(port).header("X-Platform-Key", PLATFORM_KEY);
  }

  private static void assertError(ValidatableResponse response, int status, String code) {
    response
        .statusCode(status)
        .contentType(ContentType.JSON)
        .body("error_detail.code", equalTo(code));
  }
}
