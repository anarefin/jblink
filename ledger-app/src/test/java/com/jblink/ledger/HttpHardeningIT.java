package com.jblink.ledger;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.matchesPattern;
import static org.hamcrest.Matchers.nullValue;

import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import io.restassured.http.ContentType;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.util.unit.DataSize;

/** API-8, API-9, 06 §1 and 07 §6 against the real Tomcat and filter chain. */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = "ledger.http.max-request-body-size=1KB")
@Import(LedgerContainersConfiguration.class)
class HttpHardeningIT {

  @LocalServerPort int port;

  @Value("${spring.servlet.multipart.max-file-size}")
  DataSize maxFileSize;

  @Test
  void unauthenticatedRequestsGetTheErrorEnvelopeWithHeadersAndRequestId() {
    given()
        .port(port)
        .header("X-Request-Id", "it-401")
        .when()
        .get("/balances")
        .then()
        .statusCode(401)
        .contentType(ContentType.JSON)
        .header("X-Request-Id", "it-401")
        .header("X-Content-Type-Options", "nosniff")
        .header("X-Frame-Options", "DENY")
        .header("Content-Security-Policy", "default-src 'none'")
        .header("Cache-Control", "no-store")
        .header("Strict-Transport-Security", nullValue())
        .body("error_detail.code", equalTo("AUTH_MISSING_PRINCIPAL"))
        .body("error", equalTo("no verified client certificate identity"));
  }

  @Test
  void publicResponsesCarryAGeneratedRequestIdAndHstsBehindTls() {
    given()
        .port(port)
        .header("X-Forwarded-Proto", "https")
        .when()
        .get("/")
        .then()
        .statusCode(200)
        .header("X-Request-Id", matchesPattern("[0-9a-f-]{36}"))
        .header("Strict-Transport-Security", "max-age=31536000; includeSubDomains");
  }

  @Test
  void anOversizedBodyIsRefusedWith413BeforeAuthentication() {
    given()
        .port(port)
        .contentType(ContentType.JSON)
        .body("{\"x\":\"" + "a".repeat(4096) + "\"}")
        .when()
        .post("/transactions")
        .then()
        .statusCode(413)
        .header("X-Content-Type-Options", "nosniff")
        .body("error_detail.code", equalTo("GEN_PAYLOAD_TOO_LARGE"));
  }

  @Test
  void theMultipartUploadLimitDefaultsTo256Megabytes() {
    assertThat(maxFileSize).isEqualTo(DataSize.ofMegabytes(256));
  }
}
