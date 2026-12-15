package com.jblink.ledger;

import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.startsWith;

import com.jblink.ledger.service.HotBalanceService;
import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import io.restassured.response.ValidatableResponse;
import io.restassured.specification.RequestSpecification;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;

/**
 * Jledger 15 (D-115.1, D-115.2) over HTTP: {@code POST /balances/{id}/shard} with its documented
 * codes, and rebalance transfers hidden from {@code GET /transactions} unless filtered for.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(LedgerContainersConfiguration.class)
class HotBalanceConversionIT {

  @LocalServerPort int port;
  @Autowired HotBalanceService hotBalances;

  /** The caller with every role, the admin role included (conversion is admin only). */
  static final String CALLER = TestCallers.ALL;

  String ledger;

  @BeforeEach
  void ownLedger() {
    ledger =
        json(CALLER)
            .body(Map.of("name", "convert-ledger"))
            .post("/ledgers")
            .then()
            .statusCode(201)
            .extract()
            .path("ledger_id");
  }

  @Test
  void anAdminConvertsABalanceAndItsAggregateIsUnchanged() {
    String id = balance();
    post(250, "@World", id, true);
    post(1000, "@World", id, true);

    json(CALLER)
        .body(Map.of("shard_count", 16))
        .post("/balances/" + id + "/shard")
        .then()
        .statusCode(200)
        .body("shard_count", equalTo(16))
        .body("balance", equalTo(1250))
        .body("credit_balance", equalTo(1250));
    json(CALLER)
        .body(Map.of())
        .post("/balances/" + id + "/shard")
        .then()
        .statusCode(409)
        .body("error_detail.code", equalTo("BAL_ALREADY_HOT"));
  }

  @Test
  void conversionCodes() {
    String held = balance();
    post(1000, "@World", held, true);
    json(CALLER)
        .body(
            Map.of(
                "amount",
                1,
                "precision",
                100,
                "currency",
                "USD",
                "reference",
                "ref_" + UUID.randomUUID(),
                "description",
                "hold",
                "source",
                held,
                "destination",
                balance(),
                "inflight",
                true,
                "skip_queue",
                true))
        .post("/transactions")
        .then()
        .statusCode(201);
    json(CALLER)
        .body(Map.of("shard_count", 8))
        .post("/balances/" + held + "/shard")
        .then()
        .statusCode(409)
        .body("error_detail.code", equalTo("BAL_HAS_INFLIGHT"));
    json(CALLER)
        .body(Map.of("shard_count", 8))
        .post("/balances/bln_missing/shard")
        .then()
        .statusCode(404)
        .body("error_detail.code", equalTo("BAL_NOT_FOUND"));
    json(CALLER)
        .body(Map.of("shard_count", 12))
        .post("/balances/" + balance() + "/shard")
        .then()
        .statusCode(400)
        .body("error_detail.code", equalTo("BAL_VALIDATION_ERROR"));

    // A caller that may write balances but has no admin role.
    json(TestCallers.POSTER)
        .body(Map.of("shard_count", 8))
        .post("/balances/" + balance() + "/shard")
        .then()
        .statusCode(403)
        .body("error_detail.code", equalTo("AUTH_INSUFFICIENT_PERMISSIONS"));
  }

  @Test
  void rebalanceTransfersAreListedOnlyWhenFilteredFor() {
    String id =
        json(CALLER)
            .body(Map.of("ledger_id", ledger, "currency", "USD", "hot", Map.of("shard_count", 8)))
            .post("/balances")
            .then()
            .statusCode(201)
            .extract()
            .path("balance_id");
    post(8000, "@World", id, true);
    hotBalances.rebalance();

    as(CALLER)
        .get("/transactions?balance_id_eq=" + id)
        .then()
        .statusCode(200)
        .body("$", hasSize(1));
    as(CALLER)
        .queryParam("balance_id_eq", id)
        .queryParam("reference_like", "internal.rebalance.%")
        .get("/transactions")
        .then()
        .statusCode(200)
        .body("$", hasSize(1))
        .body("[0].reference", startsWith("internal.rebalance."))
        .body("[0].source", equalTo(id))
        .body("[0].destination", equalTo(id));
    as(CALLER).get("/balances/" + id).then().body("balance", equalTo(8000));
  }

  private String balance() {
    return json(CALLER)
        .body(Map.of("ledger_id", ledger, "currency", "USD"))
        .post("/balances")
        .then()
        .statusCode(201)
        .extract()
        .path("balance_id");
  }

  private ValidatableResponse post(long minor, String source, String destination, boolean od) {
    return json(CALLER)
        .body(
            Map.of(
                "precise_amount",
                minor,
                "precision",
                100,
                "currency",
                "USD",
                "reference",
                "ref_" + UUID.randomUUID(),
                "description",
                "fund",
                "source",
                source,
                "destination",
                destination,
                "allow_overdraft",
                od,
                "skip_queue",
                true))
        .post("/transactions")
        .then()
        .statusCode(201);
  }

  private RequestSpecification json(String caller) {
    return as(caller);
  }

  private RequestSpecification as(String caller) {
    return TestCallers.as(port, caller);
  }
}
