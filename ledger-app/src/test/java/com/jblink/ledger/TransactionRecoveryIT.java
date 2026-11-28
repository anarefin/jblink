package com.jblink.ledger;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.notNullValue;

import com.jblink.ledger.testsupport.MutableClock;
import io.restassured.http.ContentType;
import io.restassured.specification.RequestSpecification;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.test.annotation.DirtiesContext;

/**
 * {@code POST /transactions/recover} end to end (05 §5, 04 §6; Jblink {@code
 * TestRecoverQueuedTransactions}). No worker runs, so a queued transfer stays QUEUED until the
 * clock passes the threshold and recovery replays it; {@code /actuator/queues} then shows the run.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "ledger.security.platform-admin-key=" + TransactionRecoveryIT.PLATFORM_KEY,
      "ledger.security.metrics-bearer-token=" + TransactionRecoveryIT.METRICS_TOKEN,
      "ledger.tenancy.master-key-bcrypt-cost=4"
    })
@Import({
  com.jblink.ledger.testsupport.LedgerContainersConfiguration.class,
  TransactionRecoveryIT.Clocks.class
})
@DirtiesContext
class TransactionRecoveryIT {

  static final String PLATFORM_KEY = "platform-it-key-recovery-0123456789";
  static final String METRICS_TOKEN = "metrics-it-token-recovery-7c2d";

  @LocalServerPort int port;
  @Autowired MutableClock clock;

  String master;
  String ledger;

  @TestConfiguration(proxyBeanMethods = false)
  static class Clocks {
    @Bean
    @Primary
    MutableClock testClock() {
      return new MutableClock(Instant.now());
    }
  }

  @BeforeEach
  void tenant() {
    clock.set(Instant.now());
    master = TestTenants.create(port, PLATFORM_KEY).get("master_key");
    ledger =
        as().body(Map.of("name", "ops"))
            .post("/ledgers")
            .then()
            .statusCode(201)
            .extract()
            .path("ledger_id");
  }

  // Jblink: "Invalid threshold".
  @Test
  void anInvalidThresholdIs400() {
    as().post("/transactions/recover?threshold=bogus")
        .then()
        .statusCode(400)
        .body("error", containsString("invalid threshold duration"))
        .body("error_detail.code", equalTo("GEN_VALIDATION_ERROR"));
  }

  @Test
  void aThresholdBelowTwoMinutesIs400() {
    as().post("/transactions/recover?threshold=1m")
        .then()
        .statusCode(400)
        .body("error_detail.code", equalTo("GEN_VALIDATION_ERROR"))
        .body("error", containsString("2m0s"));
  }

  // Jblink: "Clean state returns counts and threshold echo".
  @Test
  void aCleanStateAnswersTheCountAndEchoesTheThreshold() {
    as().post("/transactions/recover?threshold=24h")
        .then()
        .statusCode(200)
        .body("threshold", equalTo("24h0m0s"))
        .body("recovered", equalTo(0));
    as().post("/transactions/recover").then().statusCode(200).body("threshold", equalTo("2m0s"));
  }

  // Jblink: "Recovers backdated queued transaction", and the run is on /actuator/queues.
  @Test
  void aQueuedTransactionOlderThanTheThresholdIsRecovered() {
    String src = balance();
    String dst = balance();
    String reference = "ref_" + UUID.randomUUID();
    as().body(transfer(reference, src, dst))
        .post("/transactions")
        .then()
        .statusCode(201)
        .body("status", equalTo("QUEUED"));
    as().get("/transactions/reference/" + reference + "_q").then().statusCode(404);

    clock.advance(Duration.ofMinutes(10));
    as().post("/transactions/recover?threshold=5m")
        .then()
        .statusCode(200)
        .body("threshold", equalTo("5m0s"))
        .body("recovered", greaterThanOrEqualTo(1));

    as().get("/transactions/reference/" + reference + "_q")
        .then()
        .statusCode(200)
        .body("status", equalTo("APPLIED"));
    as().get("/transactions/reference/" + reference)
        .then()
        .body("status", equalTo("QUEUED"))
        .body("meta_data.recovery_status", equalTo("recovered"));
    as().get("/balances/" + dst).then().body("balance", equalTo(5000));
    given()
        .port(port)
        .header("Authorization", "Bearer " + METRICS_TOKEN)
        .get("/actuator/queues")
        .then()
        .statusCode(200)
        .body("last_recovery", notNullValue())
        .body("last_recovery.trigger", equalTo("manual"))
        .body("last_recovery.threshold", equalTo("5m0s"));
  }

  private static Map<String, Object> transfer(String reference, String source, String dest) {
    Map<String, Object> body = new HashMap<>();
    body.put("amount", 50);
    body.put("precision", 100);
    body.put("currency", "NGN");
    body.put("reference", reference);
    body.put("description", "recovery test");
    body.put("source", source);
    body.put("destination", dest);
    body.put("allow_overdraft", true);
    return body;
  }

  private String balance() {
    return as().body(Map.of("ledger_id", ledger, "currency", "NGN"))
        .post("/balances")
        .then()
        .statusCode(201)
        .extract()
        .path("balance_id");
  }

  private RequestSpecification as() {
    return given().port(port).header("X-Jblink-Key", master).contentType(ContentType.JSON);
  }
}
