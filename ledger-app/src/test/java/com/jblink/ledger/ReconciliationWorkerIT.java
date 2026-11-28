package com.jblink.ledger;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.equalTo;

import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import io.restassured.http.ContentType;
import io.restassured.specification.RequestSpecification;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.annotation.DirtiesContext;

/**
 * Ticket 36 end to end with the worker role on (08 §5.4, 10 §4 "reconciliation run"): upload a
 * statement, create a rule, {@code POST /reconciliation/start}, and poll {@code GET
 * /reconciliation/{id}} until the bounded executor has completed the run; the same for an instant
 * run. Ports Jblink {@code api/reconciliation_api_test.go} start/get scenarios over HTTP.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "ledger.security.platform-admin-key=" + ReconciliationWorkerIT.PLATFORM_KEY,
      "ledger.tenancy.master-key-bcrypt-cost=4",
      "ledger.queue.worker.enabled=true",
      "ledger.queue.worker.instance-id=reconciliation-worker-it",
      "ledger.reconciliation.poll-interval=200ms"
    })
@Import(LedgerContainersConfiguration.class)
@DirtiesContext
class ReconciliationWorkerIT {

  static final String PLATFORM_KEY = "platform-it-key-reconciliation-wrk1";

  @LocalServerPort int port;
  String master;

  @BeforeEach
  void tenant() {
    master = TestTenants.create(port, PLATFORM_KEY).get("master_key");
  }

  @Test
  void anUploadedStatementIsReconciledAsynchronously() {
    String matched = internal("12.50");
    internal("99");
    String date = Instant.now().truncatedTo(ChronoUnit.SECONDS).toString();
    String csv =
        "amount,currency,reference,description,date\n"
            + "12.50,USD,bank-1,coffee,"
            + date
            + "\n"
            + "7.00,USD,bank-2,unknown,"
            + date
            + "\n";
    String uploadId =
        as().contentType(ContentType.MULTIPART)
            .multiPart("source", "bank")
            .multiPart("file", "s.csv", csv.getBytes(StandardCharsets.UTF_8), "text/csv")
            .post("/reconciliation/upload")
            .then()
            .statusCode(200)
            .extract()
            .path("upload_id");
    String rule = rule();

    String id =
        as().body(
                Map.of(
                    "upload_id",
                    uploadId,
                    "strategy",
                    "one_to_one",
                    "matching_rule_ids",
                    List.of(rule),
                    "dry_run",
                    false))
            .post("/reconciliation/start")
            .then()
            .statusCode(200)
            .extract()
            .path("reconciliation_id");

    awaitCompleted(id);
    as().get("/reconciliation/" + id)
        .then()
        .body("upload_id", equalTo(uploadId))
        .body("matched_transactions", equalTo(1))
        .body("unmatched_transactions", equalTo(1));
    Boolean reconciled =
        as().get("/transactions/" + matched).then().extract().path("meta_data.reconciled");
    assertThat(reconciled).isTrue();
  }

  @Test
  void anInstantRunIsReconciledAsynchronously() {
    internal("5");
    Map<String, Object> ext = new HashMap<>();
    ext.put("id", "ext-1");
    ext.put("amount", 5);
    ext.put("currency", "USD");
    ext.put("date", Instant.now().toString());
    String id =
        as().body(
                Map.of("matching_rule_ids", List.of(rule()), "external_transactions", List.of(ext)))
            .post("/reconciliation/start-instant")
            .then()
            .statusCode(200)
            .extract()
            .path("reconciliation_id");
    awaitCompleted(id);
    as().get("/reconciliation/" + id).then().body("matched_transactions", equalTo(1));
  }

  void awaitCompleted(String id) {
    await()
        .atMost(Duration.ofSeconds(20))
        .untilAsserted(
            () -> as().get("/reconciliation/" + id).then().body("status", equalTo("completed")));
  }

  String rule() {
    return as().body(
            Map.of(
                "name",
                "amount",
                "criteria",
                List.of(Map.of("field", "amount", "operator", "equals", "allowable_drift", 0))))
        .post("/reconciliation/matching-rules")
        .then()
        .statusCode(201)
        .extract()
        .path("rule_id");
  }

  String internal(String amount) {
    Map<String, Object> body = new HashMap<>();
    body.put("amount", new java.math.BigDecimal(amount));
    body.put("precision", 100);
    body.put("currency", "USD");
    body.put("reference", "ref_" + UUID.randomUUID());
    body.put("description", "internal");
    body.put("source", "@World");
    body.put("destination", "@ReconSink");
    body.put("allow_overdraft", true);
    body.put("skip_queue", true);
    return as().body(body)
        .post("/transactions")
        .then()
        .statusCode(201)
        .extract()
        .path("transaction_id");
  }

  RequestSpecification as() {
    return given().port(port).header("X-Jblink-Key", master).contentType(ContentType.JSON);
  }
}
