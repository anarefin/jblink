package com.jblink.ledger;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.nullValue;
import static org.hamcrest.Matchers.startsWith;

import io.restassured.http.ContentType;
import io.restassured.response.ValidatableResponse;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistrar;

/**
 * Jledger 12 (D-112.1, D-112.2) over HTTP: {@code POST /admin/self-recon/run} runs the
 * self-reconciliation of the whole ledger now for a caller with the admin role; every other role
 * gets 403. The class has a database of its own: self-reconciliation checks every balance.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class AdminSelfReconIT {

  static final String DATABASE = "app_admin_self_recon_it";
  static final String RUN = "/admin/self-recon/run";

  @TestConfiguration(proxyBeanMethods = false)
  static class Database {
    @Bean
    static DynamicPropertyRegistrar db() {
      return OwnDatabase.registrar(DATABASE);
    }
  }

  @LocalServerPort int port;

  String balance;

  @BeforeEach
  void aFundedBalance() {
    String ledger =
        TestCallers.as(port)
            .body(Map.of("name", "recon-" + UUID.randomUUID()))
            .post("/ledgers")
            .then()
            .statusCode(201)
            .extract()
            .path("ledger_id");
    balance =
        TestCallers.as(port)
            .body(Map.of("ledger_id", ledger, "currency", "USD"))
            .post("/balances")
            .then()
            .statusCode(201)
            .extract()
            .path("balance_id");
    TestCallers.as(port)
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
  void theAdminRunsItAndGetsACleanResult() throws SQLException {
    String runId =
        TestCallers.as(port, TestCallers.ADMIN)
            .post(RUN)
            .then()
            .statusCode(200)
            .contentType(ContentType.JSON)
            .body("run_id", startsWith("sr_"))
            .body("trigger", equalTo("manual"))
            .body("scheduled_for", nullValue())
            .body("clean", equalTo(true))
            .body("balances_checked", equalTo(balanceCount()))
            .body("drifting_balances", equalTo(0))
            .body("drifts.size()", equalTo(0))
            .extract()
            .path("run_id");

    TestCallers.as(port)
        .get("/events?type=ledger.self_recon.completed")
        .then()
        .statusCode(200)
        .body("events.findAll { it.payload.run_id == '" + runId + "' }.size()", equalTo(1));
  }

  @Test
  void aDriftedBalanceIsReportedWithItsAmounts() throws SQLException {
    shiftCredit(5);
    try {
      String runId =
          TestCallers.as(port, TestCallers.ADMIN)
              .post(RUN)
              .then()
              .statusCode(200)
              .body("clean", equalTo(false))
              .body("drifting_balances", equalTo(1))
              .body("drifts[0].balance_id", equalTo(balance))
              .body("drifts[0].fields.credit_balance.stored", equalTo("1255"))
              .body("drifts[0].fields.credit_balance.recomputed", equalTo("1250"))
              .body("drifts[0].fields.balance.stored", equalTo("1255"))
              .extract()
              .path("run_id");

      TestCallers.as(port)
          .get("/events?type=ledger.self_recon.drift")
          .then()
          .statusCode(200)
          .body("events.findAll { it.payload.run_id == '" + runId + "' }.size()", equalTo(1))
          .body(
              "events.find { it.payload.run_id == '" + runId + "' }.payload.drifts[0].balance_id",
              equalTo(balance));
    } finally {
      // Undo the drift: the other tests of this class run self-recon over the same database.
      shiftCredit(-5);
    }
  }

  @Test
  void callersWithoutTheAdminRoleAreRefused() {
    assertError(
        TestCallers.as(port, TestCallers.OPS_RECON).post(RUN).then(),
        403,
        "AUTH_INSUFFICIENT_PERMISSIONS");
    assertError(
        TestCallers.as(port, TestCallers.POSTER).post(RUN).then(),
        403,
        "AUTH_INSUFFICIENT_PERMISSIONS");
    assertError(
        TestCallers.as(port, TestCallers.UNKNOWN).post(RUN).then(),
        403,
        "AUTH_INSUFFICIENT_PERMISSIONS");
    assertError(given().port(port).post(RUN).then(), 401, "AUTH_MISSING_PRINCIPAL");
  }

  /** Adds {@code amount} minor units to the stored credit (and balance) of the test's balance. */
  private void shiftCredit(int amount) throws SQLException {
    try (Connection c = OwnDatabase.superuser(DATABASE)) {
      try (Statement s = c.createStatement()) {
        s.execute("SET session_replication_role = replica");
      }
      try (PreparedStatement ps =
          c.prepareStatement(
              "UPDATE ledger.balances SET credit_balance = credit_balance + ?,"
                  + " balance = balance + ? WHERE balance_id = ?")) {
        ps.setInt(1, amount);
        ps.setInt(2, amount);
        ps.setString(3, balance);
        assertThat(ps.executeUpdate()).isOne();
      }
    }
  }

  /** Every balance self-reconciliation compares: the whole (own) database. */
  private static int balanceCount() throws SQLException {
    try (Connection c = OwnDatabase.superuser(DATABASE);
        Statement s = c.createStatement();
        ResultSet rs = s.executeQuery("SELECT count(*) FROM ledger.balances_aggregate")) {
      rs.next();
      return rs.getInt(1);
    }
  }

  private static void assertError(ValidatableResponse response, int status, String code) {
    response
        .statusCode(status)
        .contentType(ContentType.JSON)
        .body("error_detail.code", equalTo(code));
  }
}
