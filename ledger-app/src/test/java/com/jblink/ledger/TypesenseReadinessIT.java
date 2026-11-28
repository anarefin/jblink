package com.jblink.ledger;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasKey;
import static org.hamcrest.Matchers.not;

import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.health.actuate.endpoint.HealthEndpointGroup;
import org.springframework.boot.health.actuate.endpoint.HealthEndpointGroups;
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

  @Autowired HealthEndpointGroups healthGroups;

  @Test
  void readinessCoversTypesenseAlongsideTheDatabaseAndRedis() {
    HealthEndpointGroup readiness = healthGroups.get("readiness");
    assertThat(readiness.isMember("typesense")).isTrue();
    assertThat(readiness.isMember("db")).isTrue();
    assertThat(readiness.isMember("redis")).isTrue();
    assertThat(healthGroups.get("liveness").isMember("typesense")).isFalse();
  }

  @Test
  void anUnreachableTypesenseMakesTheAppNotReadyButStillLive() {
    given()
        .port(port)
        .get("/actuator/health/readiness")
        .then()
        .statusCode(503)
        .body("status", equalTo("DOWN"))
        .body("$", not(hasKey("components")));
    given().port(port).get("/actuator/health/liveness").then().statusCode(200);
  }
}
