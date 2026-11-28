package com.jblink.ledger;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.equalTo;

import com.jblink.ledger.testsupport.LedgerContainers;
import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import io.restassured.http.ContentType;
import io.restassured.specification.RequestSpecification;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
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
 * 08 §4, 09 §2: with {@code ledger.search.typesense.url} empty, the ledger still writes {@code
 * INDEX} outbox events, and they complete without error; the search endpoints answer 503 {@code
 * SRCH_FAILED}; readiness has no {@code typesense} check.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "ledger.security.platform-admin-key=" + SearchDisabledIT.PLATFORM_KEY,
      "ledger.tenancy.master-key-bcrypt-cost=4"
    })
@Import(LedgerContainersConfiguration.class)
class SearchDisabledIT {

  static final String PLATFORM_KEY = "platform-it-key-nosearch-012345678";

  @LocalServerPort int port;
  @Autowired HealthEndpointGroups health;

  String tenant;
  String master;

  @BeforeEach
  void tenant() {
    Map<String, String> t = TestTenants.create(port, PLATFORM_KEY);
    tenant = t.get("tenant_id");
    master = t.get("master_key");
  }

  @Test
  void searchEndpointsAnswer503SrchFailed() {
    as().body(Map.of("q", "*"))
        .post("/search/ledgers")
        .then()
        .statusCode(503)
        .body("error_detail.code", equalTo("SRCH_FAILED"));
    as().body(Map.of("searches", List.of(Map.of("collection", "ledgers", "q", "*"))))
        .post("/multi-search")
        .then()
        .statusCode(503)
        .body("error_detail.code", equalTo("SRCH_FAILED"));
  }

  // 08 §4, ticket 34.
  @Test
  void reindexEndpointsAnswer503SrchFailed() {
    as().body("{}")
        .post("/search/reindex")
        .then()
        .statusCode(503)
        .body("error_detail.code", equalTo("SRCH_FAILED"));
    as().get("/search/reindex")
        .then()
        .statusCode(503)
        .body("error_detail.code", equalTo("SRCH_FAILED"));
  }

  @Test
  void indexEventsAreWrittenAndCompleteWithoutIndexing() {
    String ledger =
        as().body(Map.of("name", "nosearch-" + UUID.randomUUID()))
            .post("/ledgers")
            .then()
            .statusCode(201)
            .extract()
            .path("ledger_id");
    await()
        .atMost(Duration.ofSeconds(15))
        .untilAsserted(() -> assertThat(indexEventStatuses(ledger)).containsExactly("completed"));
  }

  @Test
  void readinessHasNoTypesenseCheck() {
    assertThat(health.get("readiness").isMember("typesense")).isFalse();
  }

  private List<String> indexEventStatuses(String aggregateId) throws SQLException {
    try (Connection c = LedgerContainers.superuserConnection();
        PreparedStatement s =
            c.prepareStatement(
                "SELECT status FROM ledger.outbox_events"
                    + " WHERE tenant_id = ? AND event_type = 'INDEX' AND aggregate_id = ?")) {
      s.setString(1, tenant);
      s.setString(2, aggregateId);
      List<String> statuses = new ArrayList<>();
      try (ResultSet r = s.executeQuery()) {
        while (r.next()) {
          statuses.add(r.getString(1));
        }
      }
      return statuses;
    }
  }

  private RequestSpecification as() {
    return given().port(port).header("X-Jblink-Key", master).contentType(ContentType.JSON);
  }
}
