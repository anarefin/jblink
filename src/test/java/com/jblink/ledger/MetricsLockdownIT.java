package com.jblink.ledger;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;

import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import io.restassured.http.ContentType;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;

/** 07 §7: in secure mode with no metrics token configured, the scrape is locked down. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(LedgerContainersConfiguration.class)
class MetricsLockdownIT {

  @LocalServerPort int port;

  @Test
  void secureModeWithoutAConfiguredTokenIs403MetricsDisabled() {
    for (String path : new String[] {"/metrics", "/actuator/prometheus"}) {
      given()
          .port(port)
          .header("Authorization", "Bearer anything")
          .get(path)
          .then()
          .statusCode(403)
          .contentType(ContentType.JSON)
          .body("error_detail.code", equalTo("AUTH_METRICS_DISABLED"));
    }
  }
}
