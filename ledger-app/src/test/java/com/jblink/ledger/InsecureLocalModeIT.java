package com.jblink.ledger;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.anyOf;
import static org.hamcrest.Matchers.emptyString;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.nullValue;

import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;

/**
 * 07 §4.1, ADR 0005: {@code secure=false} under {@code local} opens the ledger API to requests
 * without a client certificate identity, never /admin.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = "ledger.security.secure=false")
@ActiveProfiles("local")
@Import(LedgerContainersConfiguration.class)
class InsecureLocalModeIT {

  @LocalServerPort int port;

  @Test
  void ledgerPathsNeedNoCallerAndRunWithoutAnActor() {
    given()
        .port(port)
        .get("/test-probe/caller")
        .then()
        .statusCode(200)
        .body("actor", nullValue())
        .body("db_actor", anyOf(nullValue(), emptyString()));
    given().port(port).get("/ledgers?limit=1").then().statusCode(200);
  }

  @Test
  void theAdminApiStillNeedsAnAdminCaller() {
    given()
        .port(port)
        .get("/admin/verify-chain")
        .then()
        .statusCode(401)
        .body("error_detail.code", equalTo("AUTH_MISSING_PRINCIPAL"));
    TestCallers.as(port, TestCallers.READER)
        .get("/admin/verify-chain")
        .then()
        .statusCode(403)
        .body("error_detail.code", equalTo("AUTH_INSUFFICIENT_PERMISSIONS"));
  }

  // Jledger ticket 02 (D-102.1): the backup API is removed, so its routes are plain 404s.
  @Test
  void theRemovedBackupEndpointsAre404() {
    for (String path : java.util.List.of("/backup", "/backup-s3")) {
      given()
          .port(port)
          .get(path)
          .then()
          .statusCode(404)
          .body("error_detail.code", equalTo("GEN_NOT_FOUND"));
    }
  }
}
