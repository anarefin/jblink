package com.jblink.ledger;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.startsWith;

import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.service.HotBalanceService;
import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import io.restassured.http.ContentType;
import io.restassured.response.ValidatableResponse;
import io.restassured.specification.RequestSpecification;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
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
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "ledger.security.platform-admin-key=" + HotBalanceConversionIT.PLATFORM_KEY,
      "ledger.tenancy.master-key-bcrypt-cost=4"
    })
@Import(LedgerContainersConfiguration.class)
class HotBalanceConversionIT {

  static final String PLATFORM_KEY = "platform-it-key-hot-convert-01";

  @LocalServerPort int port;
  @Autowired HotBalanceService hotBalances;

  String tenant;
  String master;
  String ledger;

  @BeforeEach
  void tenant() {
    var created =
        given()
            .port(port)
            .header("X-Platform-Key", PLATFORM_KEY)
            .contentType(ContentType.JSON)
            .body(Map.of("name", "convert-" + UUID.randomUUID()))
            .post("/admin/tenants")
            .then()
            .statusCode(201)
            .extract();
    master = created.path("master_key");
    tenant = created.path("tenant_id");
    ledger =
        json(master)
            .body(Map.of("name", "convert-ledger"))
            .post("/ledgers")
            .then()
            .statusCode(201)
            .extract()
            .path("ledger_id");
  }

  @Test
  void theTenantAdminConvertsABalanceAndItsAggregateIsUnchanged() {
    String id = balance();
    post(250, "@World", id, true);
    post(1000, "@World", id, true);

    json(master)
        .body(Map.of("shard_count", 16))
        .post("/balances/" + id + "/shard")
        .then()
        .statusCode(200)
        .body("shard_count", equalTo(16))
        .body("balance", equalTo(1250))
        .body("credit_balance", equalTo(1250));
    json(master)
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
    json(master)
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
    json(master)
        .body(Map.of("shard_count", 8))
        .post("/balances/" + held + "/shard")
        .then()
        .statusCode(409)
        .body("error_detail.code", equalTo("BAL_HAS_INFLIGHT"));
    json(master)
        .body(Map.of("shard_count", 8))
        .post("/balances/bln_missing/shard")
        .then()
        .statusCode(404)
        .body("error_detail.code", equalTo("BAL_NOT_FOUND"));
    json(master)
        .body(Map.of("shard_count", 12))
        .post("/balances/" + balance() + "/shard")
        .then()
        .statusCode(400)
        .body("error_detail.code", equalTo("BAL_VALIDATION_ERROR"));

    String apiKey =
        json(master)
            .body(
                Map.of(
                    "name",
                    "writer",
                    "owner",
                    "owner_1",
                    "scopes",
                    List.of("*:*"),
                    "expires_at",
                    Instant.now().plus(1, ChronoUnit.DAYS).toString()))
            .post("/api-keys")
            .then()
            .statusCode(201)
            .extract()
            .path("key");
    json(apiKey)
        .body(Map.of("shard_count", 8))
        .post("/balances/" + balance() + "/shard")
        .then()
        .statusCode(403)
        .body("error_detail.code", equalTo("AUTH_INSUFFICIENT_PERMISSIONS"));
  }

  @Test
  void rebalanceTransfersAreListedOnlyWhenFilteredFor() {
    String id =
        json(master)
            .body(Map.of("ledger_id", ledger, "currency", "USD", "hot", Map.of("shard_count", 8)))
            .post("/balances")
            .then()
            .statusCode(201)
            .extract()
            .path("balance_id");
    post(8000, "@World", id, true);
    TenantContext.callAs(tenant, hotBalances::rebalanceTenant);

    as(master)
        .get("/transactions?balance_id_eq=" + id)
        .then()
        .statusCode(200)
        .body("$", hasSize(1));
    as(master)
        .queryParam("balance_id_eq", id)
        .queryParam("reference_like", "internal.rebalance.%")
        .get("/transactions")
        .then()
        .statusCode(200)
        .body("$", hasSize(1))
        .body("[0].reference", startsWith("internal.rebalance."))
        .body("[0].source", equalTo(id))
        .body("[0].destination", equalTo(id));
    as(master).get("/balances/" + id).then().body("balance", equalTo(8000));
  }

  private String balance() {
    return json(master)
        .body(Map.of("ledger_id", ledger, "currency", "USD"))
        .post("/balances")
        .then()
        .statusCode(201)
        .extract()
        .path("balance_id");
  }

  private ValidatableResponse post(long minor, String source, String destination, boolean od) {
    return json(master)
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

  private RequestSpecification json(String key) {
    return as(key).contentType(ContentType.JSON);
  }

  private RequestSpecification as(String key) {
    return given().port(port).header("X-Jblink-Key", key);
  }
}
