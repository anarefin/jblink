package com.jblink.ledger;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasKey;
import static org.hamcrest.Matchers.not;

import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import io.restassured.http.ContentType;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;

/**
 * Jledger ticket 02 (Q14/15, Q18; D-102.1, D-102.2): lineage / fund allocation and the backup API
 * are gone. Their routes answer 404 {@code GEN_NOT_FOUND}, and balance creation treats the former
 * lineage fields as unknown parameters.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "ledger.security.platform-admin-key=" + LineageBackupRemovedIT.PLATFORM_KEY,
      "ledger.tenancy.master-key-bcrypt-cost=4"
    })
@Import(LedgerContainersConfiguration.class)
class LineageBackupRemovedIT {

  static final String PLATFORM_KEY = "platform-it-key-removed-02-0123456";

  @LocalServerPort int port;

  String master;

  @BeforeEach
  void tenant() {
    master = TestTenants.create(port, PLATFORM_KEY).get("master_key");
  }

  @Test
  void theLineageRoutesAre404() {
    for (String path : List.of("/balances/bln_x/lineage", "/transactions/txn_x/lineage")) {
      given()
          .port(port)
          .header("X-Jblink-Key", master)
          .get(path)
          .then()
          .statusCode(404)
          .contentType(ContentType.JSON)
          .body("error_detail.code", equalTo("GEN_NOT_FOUND"));
    }
  }

  @Test
  void theBackupRoutesAre404() {
    for (String path : List.of("/backup", "/backup-s3")) {
      given()
          .port(port)
          .header("X-Jblink-Key", master)
          .get(path)
          .then()
          .statusCode(404)
          .contentType(ContentType.JSON)
          .body("error_detail.code", equalTo("GEN_NOT_FOUND"));
    }
  }

  // They are no longer platform-admin routes: the platform key is refused as on any tenant route.
  @Test
  void thePlatformKeyNoLongerReachesTheBackupRoutes() {
    given().port(port).header("X-Platform-Key", PLATFORM_KEY).get("/backup").then().statusCode(401);
  }

  @Test
  void aBalanceNoLongerAcceptsOrReturnsLineageFields() {
    String ledger =
        given()
            .port(port)
            .header("X-Jblink-Key", master)
            .contentType(ContentType.JSON)
            .body(Map.of("name", "removed-02"))
            .post("/ledgers")
            .then()
            .statusCode(201)
            .extract()
            .path("ledger_id");
    for (Map.Entry<String, Object> field :
        Map.<String, Object>of("track_fund_lineage", true, "allocation_strategy", "FIFO")
            .entrySet()) {
      given()
          .port(port)
          .header("X-Jblink-Key", master)
          .contentType(ContentType.JSON)
          .body(Map.of("ledger_id", ledger, "currency", "USD", field.getKey(), field.getValue()))
          .post("/balances")
          .then()
          .statusCode(400)
          .body("error_detail.code", equalTo("BAL_VALIDATION_ERROR"));
    }
    given()
        .port(port)
        .header("X-Jblink-Key", master)
        .contentType(ContentType.JSON)
        .body(Map.of("ledger_id", ledger, "currency", "USD"))
        .post("/balances")
        .then()
        .statusCode(201)
        .body("$", not(hasKey("track_fund_lineage")))
        .body("$", not(hasKey("allocation_strategy")));
  }
}
