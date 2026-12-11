package com.jblink.ledger;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;

import com.jblink.ledger.testsupport.LedgerContainers;
import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import io.restassured.http.ContentType;
import io.restassured.response.ValidatableResponse;
import io.restassured.specification.RequestSpecification;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.health.actuate.endpoint.HealthEndpointGroups;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;

/**
 * jledger ticket 04 (Q14/15): Typesense search and accounts are removed. Their routes answer 404
 * {@code GEN_NOT_FOUND}, nothing is queued for indexing, readiness has no {@code typesense} check
 * and the {@code accounts} table is gone.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "ledger.security.platform-admin-key=" + SearchAndAccountsRemovedIT.PLATFORM_KEY,
      "ledger.tenancy.master-key-bcrypt-cost=4"
    })
@Import(LedgerContainersConfiguration.class)
class SearchAndAccountsRemovedIT {

  static final String PLATFORM_KEY = "platform-it-key-removed-0123456789";

  @LocalServerPort int port;
  @Autowired HealthEndpointGroups health;

  String master;

  @BeforeEach
  void tenant() {
    master = TestTenants.create(port, PLATFORM_KEY).get("master_key");
  }

  @Test
  void searchRoutesAnswer404() {
    notFound(as().body(Map.of("q", "*")).post("/search/ledgers").then());
    notFound(
        as().body(Map.of("searches", List.of(Map.of("collection", "ledgers", "q", "*"))))
            .post("/multi-search")
            .then());
    notFound(as().body("{}").post("/search/reindex").then());
    notFound(as().get("/search/reindex").then());
  }

  @Test
  void accountRoutesAnswer404() {
    notFound(as().body(Map.of("name", "a", "ledger_id", "ldg_x")).post("/accounts").then());
    notFound(as().get("/accounts").then());
    notFound(as().get("/accounts/acc_" + UUID.randomUUID()).then());
    notFound(as().body("{}").post("/accounts/filter").then());
    notFound(as().get("/mocked-account").then());
  }

  @Test
  void nothingIsQueuedForIndexing() throws SQLException {
    String ledger =
        as().body(Map.of("name", "noindex-" + UUID.randomUUID()))
            .post("/ledgers")
            .then()
            .statusCode(201)
            .extract()
            .path("ledger_id");
    assertThat(
            count(
                "SELECT count(*) FROM ledger.outbox_events"
                    + " WHERE event_type = 'INDEX' AND aggregate_id = ?",
                ledger))
        .isZero();
  }

  @Test
  void readinessHasNoTypesenseCheck() {
    assertThat(health.get("readiness").isMember("typesense")).isFalse();
  }

  @Test
  void theAccountsTableIsDropped() throws SQLException {
    assertThat(
            count(
                "SELECT count(*) FROM information_schema.tables"
                    + " WHERE table_schema = 'ledger' AND table_name = ?",
                "accounts"))
        .isZero();
  }

  private static void notFound(ValidatableResponse response) {
    response.statusCode(404).body("error_detail.code", equalTo("GEN_NOT_FOUND"));
  }

  private static long count(String sql, String arg) throws SQLException {
    try (Connection c = LedgerContainers.superuserConnection();
        PreparedStatement s = c.prepareStatement(sql)) {
      s.setString(1, arg);
      try (ResultSet r = s.executeQuery()) {
        r.next();
        return r.getLong(1);
      }
    }
  }

  private RequestSpecification as() {
    return given().port(port).header("X-Jblink-Key", master).contentType(ContentType.JSON);
  }
}
