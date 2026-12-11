package com.jblink.ledger;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;

import com.jblink.ledger.service.BalanceService;
import com.jblink.ledger.service.HashChainService;
import com.jblink.ledger.service.LedgerService;
import com.jblink.ledger.service.TransactionService;
import com.jblink.ledger.service.model.NewBalance;
import com.jblink.ledger.service.model.NewLedger;
import com.jblink.ledger.service.model.NewTransaction;
import io.restassured.http.ContentType;
import io.restassured.response.ValidatableResponse;
import java.math.BigDecimal;
import java.sql.Connection;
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
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistrar;

/**
 * 03 §13, 07 §1: {@code GET /admin/verify-chain} gives the admin the same report as the {@code
 * verify-chain} command; callers without the admin role are refused. The class has a database of
 * its own: the hash chain is ledger-wide.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class AdminVerifyChainIT {

  static final String DATABASE = "app_admin_verify_chain_it";

  @TestConfiguration(proxyBeanMethods = false)
  static class Database {
    @Bean
    static DynamicPropertyRegistrar db() {
      return OwnDatabase.registrar(DATABASE);
    }
  }

  @LocalServerPort int port;
  @Autowired LedgerService ledgers;
  @Autowired BalanceService balances;
  @Autowired TransactionService transactions;
  @Autowired HashChainService chain;

  @Test
  void theAdminGetsACleanReportThenTheFirstDivergence() throws SQLException {
    long before =
        ((Number)
                TestCallers.as(port, TestCallers.ADMIN)
                    .get("/admin/verify-chain")
                    .then()
                    .statusCode(200)
                    .body("verified", equalTo(true))
                    .extract()
                    .path("last_seq"))
            .longValue();
    List<String> ids = new ArrayList<>();
    seal(3, ids);

    TestCallers.as(port, TestCallers.ADMIN)
        .get("/admin/verify-chain")
        .then()
        .statusCode(200)
        .contentType(ContentType.JSON)
        .body("verified", equalTo(true))
        .body("last_seq", equalTo((int) before + 3))
        .body("head_hash", notNullValue())
        .body("broken_seq", nullValue())
        .body("broken_transaction_id", nullValue())
        .body("reason", nullValue());

    try (Connection c = OwnDatabase.superuser(DATABASE);
        PreparedStatement ps =
            c.prepareStatement(
                "UPDATE ledger.transactions SET chain_hash = repeat('b', 64)"
                    + " WHERE transaction_id = ?")) {
      ps.setString(1, ids.get(2));
      assertThat(ps.executeUpdate()).isOne();
    }

    TestCallers.as(port, TestCallers.ADMIN)
        .get("/admin/verify-chain")
        .then()
        .statusCode(200)
        .body("verified", equalTo(false))
        .body("broken_seq", equalTo((int) before + 3))
        .body("broken_transaction_id", equalTo(ids.get(2)))
        .body("reason", notNullValue())
        .body("last_seq", equalTo((int) before + 2));
  }

  @Test
  void callersWithoutTheAdminRoleAreRefused() {
    assertError(
        TestCallers.as(port, TestCallers.POSTER).get("/admin/verify-chain").then(),
        403,
        "AUTH_INSUFFICIENT_PERMISSIONS");
    assertError(
        TestCallers.as(port, TestCallers.READER).get("/admin/verify-chain").then(),
        403,
        "AUTH_INSUFFICIENT_PERMISSIONS");
    assertError(
        given().port(port).get("/admin/verify-chain").then(), 401, "AUTH_MISSING_PRINCIPAL");
  }

  private void seal(int rows, List<String> ids) {
    String ledger =
        ledgers.create(new NewLedger("chain-" + UUID.randomUUID(), Map.of())).ledgerId();
    String balance =
        balances.create(new NewBalance(ledger, "USD", 100L, null, Map.of())).balanceId();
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
  }

  private static void assertError(ValidatableResponse response, int status, String code) {
    response
        .statusCode(status)
        .contentType(ContentType.JSON)
        .body("error_detail.code", equalTo(code));
  }
}
