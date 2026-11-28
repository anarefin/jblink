package com.jblink.ledger;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.nullValue;

import io.restassured.http.ContentType;
import io.restassured.specification.RequestSpecification;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;

/**
 * {@code ledger.transaction.idempotent-replay=false} (TE-2, D-13, 06 §4): a repeated reference is
 * Jblink's plain 409 {@code TXN_DUPLICATE_REFERENCE}, whatever the body. Ports the
 * duplicate-reference scenarios of Jblink {@code api/transaction_api_test.go} and {@code
 * api/transaction_queue_durability_test.go} ({@code
 * TestQueuedTransactionDuplicateReferenceConflicts}, on the sync path until ticket 13).
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "ledger.security.platform-admin-key=" + TransactionDuplicateReferenceIT.PLATFORM_KEY,
      "ledger.tenancy.master-key-bcrypt-cost=4",
      "ledger.transaction.idempotent-replay=false"
    })
@Import(com.jblink.ledger.testsupport.LedgerContainersConfiguration.class)
class TransactionDuplicateReferenceIT {

  static final String PLATFORM_KEY = "platform-it-key-duplicate-ref-0123";

  @LocalServerPort int port;

  String master;
  String ledger;

  @BeforeEach
  void tenant() {
    master = TestTenants.create(port, PLATFORM_KEY).get("master_key");
    ledger =
        as().body(Map.of("name", "ops"))
            .post("/ledgers")
            .then()
            .statusCode(201)
            .extract()
            .path("ledger_id");
  }

  // TestRecordTransaction duplicate reference: an identical resend is refused with Jblink's
  // message.
  @Test
  void anIdenticalResendIs409DuplicateReference() {
    String reference = "ref_" + UUID.randomUUID();
    Map<String, Object> body = txn(balance(), balance(), reference);
    as().body(body).post("/transactions").then().statusCode(201);
    as().body(body)
        .post("/transactions")
        .then()
        .statusCode(409)
        .header("Idempotent-Replayed", nullValue())
        .body("error", equalTo("reference " + reference + " has already been used"))
        .body("error_detail.code", equalTo("TXN_DUPLICATE_REFERENCE"));
  }

  // TestQueuedTransactionDuplicateReferenceConflicts: a different body under the reference too.
  @Test
  void aDifferentBodyIs409DuplicateReference() {
    String reference = "ref_" + UUID.randomUUID();
    String src = balance();
    String dst = balance();
    as().body(txn(src, dst, reference)).post("/transactions").then().statusCode(201);
    Map<String, Object> other = txn(dst, src, reference);
    other.put("amount", 7);
    as().body(other)
        .post("/transactions")
        .then()
        .statusCode(409)
        .body("error", equalTo("reference " + reference + " has already been used"))
        .body("error_detail.code", equalTo("TXN_DUPLICATE_REFERENCE"));
  }

  private Map<String, Object> txn(String source, String destination, String reference) {
    Map<String, Object> body = new HashMap<>();
    body.put("amount", 1);
    body.put("reference", reference);
    body.put("description", "payout");
    body.put("currency", "USD");
    body.put("precision", 100);
    body.put("source", source);
    body.put("destination", destination);
    body.put("allow_overdraft", true);
    body.put("skip_queue", true);
    return body;
  }

  private String balance() {
    return as().body(Map.of("ledger_id", ledger, "currency", "USD"))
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
