package com.jblink.ledger;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;

import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import io.restassured.http.ContentType;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;

/**
 * Errors of an authenticated caller (ADR 0005, 06 §1). The client-certificate filter must not turn
 * the servlet container's {@code ERROR} dispatch to {@code /error} into a 401: that dispatch
 * carries no fresh identity, and the response it renders is the original request's.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(LedgerContainersConfiguration.class)
class ErrorDispatchIT {

  @LocalServerPort int port;

  @Test
  void anUnknownRouteOfAnAuthenticatedCallerIsTheNotFoundEnvelope() {
    TestCallers.as(port, TestCallers.READER)
        .get("/ledgers/no/such/route")
        .then()
        .statusCode(404)
        .contentType(ContentType.JSON)
        .body("error_detail.code", equalTo("GEN_NOT_FOUND"))
        .body("error", equalTo("resource not found"));
  }

  @Test
  void anErrorDispatchOfAnAuthenticatedCallerKeepsItsStatusAndAJsonErrorBody() {
    TestCallers.as(port, TestCallers.READER)
        .get("/ledgers/test-probe/send-error")
        .then()
        .log()
        .ifValidationFails()
        .statusCode(500)
        .contentType(ContentType.JSON)
        .body("error_detail.code", equalTo("GEN_INTERNAL"));
  }

  @Test
  void callingTheErrorPathDirectlyStillNeedsAnIdentity() {
    given()
        .port(port)
        .get("/error")
        .then()
        .statusCode(401)
        .body("error_detail.code", equalTo("AUTH_MISSING_PRINCIPAL"));
  }
}
