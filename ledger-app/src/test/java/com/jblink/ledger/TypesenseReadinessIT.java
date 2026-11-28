package com.jblink.ledger;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;

import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;

/** 09 §2: with search enabled, readiness also needs Typesense; liveness does not. */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = "ledger.search.typesense.url=http://127.0.0.1:1")
@Import(LedgerContainersConfiguration.class)
class TypesenseReadinessIT {

  @LocalServerPort int port;

  @Test
  void anUnreachableTypesenseMakesTheAppNotReadyButStillLive() {
    given()
        .port(port)
        .get("/actuator/health/readiness")
        .then()
        .statusCode(503)
        .body("components.typesense.status", equalTo("DOWN"))
        .body("components.db.status", equalTo("UP"));
    given().port(port).get("/actuator/health/liveness").then().statusCode(200);
  }
}
