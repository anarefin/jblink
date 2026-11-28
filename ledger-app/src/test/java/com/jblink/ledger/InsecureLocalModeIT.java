package com.jblink.ledger;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;

import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;

/** 07 §4.1: {@code secure=false} under {@code local} opens the tenant API, never /admin. */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = "ledger.security.secure=false")
@ActiveProfiles("local")
@Import(LedgerContainersConfiguration.class)
class InsecureLocalModeIT {

  @LocalServerPort int port;

  @Test
  void tenantPathsNeedNoCredentialButSeeNoTenantRows() {
    given()
        .port(port)
        .get("/test-probe/tenant")
        .then()
        .statusCode(200)
        .body("db_setting", equalTo(""))
        .body("general_ledgers.size()", equalTo(0));
  }

  @Test
  void theAdminApiStillNeedsThePlatformAdmin() {
    given()
        .port(port)
        .get("/admin/tenants")
        .then()
        .statusCode(401)
        .body("error_detail.code", equalTo("AUTH_MISSING_API_KEY"));
  }

  // Ticket 39: the backup endpoints stay platform-admin only with secure=false.
  @Test
  void theBackupEndpointsStillNeedThePlatformAdmin() {
    for (String path : java.util.List.of("/backup", "/backup-s3")) {
      given()
          .port(port)
          .get(path)
          .then()
          .statusCode(401)
          .body("error_detail.code", equalTo("AUTH_MISSING_API_KEY"));
    }
  }
}
