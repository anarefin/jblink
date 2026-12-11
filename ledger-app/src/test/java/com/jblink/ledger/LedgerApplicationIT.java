package com.jblink.ledger;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;

import com.jblink.ledger.app.config.LedgerProperties;
import com.jblink.ledger.testsupport.LedgerContainers;
import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import io.restassured.http.ContentType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;

// A context of its own (the property only makes it unique), so its start-up is in the captured
// output instead of in an earlier class's cached context.
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = "ledger.outbox.lag-threshold=301s")
@Import(LedgerContainersConfiguration.class)
@ExtendWith(OutputCaptureExtension.class)
class LedgerApplicationIT {

  @LocalServerPort int port;

  @Autowired Environment environment;

  @Autowired LedgerProperties ledgerProperties;

  @Test
  void rootAnswersServerRunningWithoutCredentials() {
    given()
        .port(port)
        .when()
        .get("/")
        .then()
        .statusCode(200)
        .contentType(ContentType.JSON)
        .body(equalTo("\"server running...\""));
  }

  @Test
  void healthReportsUpAgainstTheRealDatabase() {
    given()
        .port(port)
        .when()
        .get("/health")
        .then()
        .statusCode(200)
        .contentType(ContentType.JSON)
        .body("status", equalTo("UP"));
  }

  @Test
  void otherEndpointsNeedACallerIdentity() {
    given()
        .port(port)
        .when()
        .get("/balances")
        .then()
        .statusCode(401)
        .body("error_detail.code", equalTo("AUTH_MISSING_PRINCIPAL"));
  }

  @Test
  void settingsBindUnderTheLedgerPrefixWithDefaults() {
    assertThat(ledgerProperties.projectName()).isEqualTo("ledger");
    assertThat(ledgerProperties.command()).isNull();
    assertThat(environment.getProperty("spring.threads.virtual.enabled", Boolean.class)).isTrue();
  }

  @Test
  void startupAndHealthLogsContainNoSecrets(CapturedOutput output) {
    given().port(port).when().get("/health").then().statusCode(200);

    assertThat(output.getAll())
        .contains("Started LedgerApplicationIT")
        .doesNotContain(LedgerContainers.APP_PASSWORD)
        .doesNotContain(LedgerContainers.OWNER_PASSWORD)
        .doesNotContainIgnoringCase("generated security password");
  }
}
