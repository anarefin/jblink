package com.jblink.ledger;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasKey;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.notNullValue;

import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import io.restassured.http.ContentType;
import io.restassured.response.ValidatableResponse;
import io.restassured.specification.RequestSpecification;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;

/**
 * Jledger 14 (Q12, D-114) over HTTP: {@code POST /balances} with {@code hot}, the shard count in
 * the response, shards never exposed, and concurrent credits seen as one aggregate.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "ledger.security.platform-admin-key=" + HotBalancesIT.PLATFORM_KEY,
      "ledger.tenancy.master-key-bcrypt-cost=4"
    })
@Import(LedgerContainersConfiguration.class)
class HotBalancesIT {

  static final String PLATFORM_KEY = "platform-it-key-hot-balances-01";

  @LocalServerPort int port;

  String master;
  String ledger;

  @BeforeEach
  void tenant() {
    master =
        given()
            .port(port)
            .header("X-Platform-Key", PLATFORM_KEY)
            .contentType(ContentType.JSON)
            .body(Map.of("name", "hot-" + UUID.randomUUID()))
            .post("/admin/tenants")
            .then()
            .statusCode(201)
            .extract()
            .path("master_key");
    ledger =
        json()
            .body(Map.of("name", "hot-ledger"))
            .post("/ledgers")
            .then()
            .statusCode(201)
            .extract()
            .path("ledger_id");
  }

  @Test
  void aHotBalanceIsCreatedWithItsShardCount() {
    create(Map.of("ledger_id", ledger, "currency", "USD", "hot", Map.of("shard_count", 8)))
        .statusCode(201)
        .body("shard_count", equalTo(8))
        .body("balance", equalTo(0))
        .body("$", not(hasKey("shards")));
  }

  @Test
  void anEmptyHotObjectMeans32Shards() {
    create(Map.of("ledger_id", ledger, "currency", "USD", "hot", Map.of()))
        .statusCode(201)
        .body("shard_count", equalTo(32));
  }

  @Test
  void anOrdinaryBalanceHasNoShardCount() {
    create(Map.of("ledger_id", ledger, "currency", "USD"))
        .statusCode(201)
        .body("$", not(hasKey("shard_count")));
  }

  @Test
  void aShardCountOutsideTheAllowedSetIs400() {
    for (Object bad : List.of(7, 0, 128, 32.5, -8)) {
      create(Map.of("ledger_id", ledger, "currency", "USD", "hot", Map.of("shard_count", bad)))
          .statusCode(400)
          .body("error_detail.code", equalTo("BAL_VALIDATION_ERROR"))
          .body("errors.hot", notNullValue());
    }
  }

  @Test
  void concurrentCreditsToAHotBalanceReadAsOneAggregate() throws Exception {
    String hot =
        create(Map.of("ledger_id", ledger, "currency", "USD", "hot", Map.of("shard_count", 16)))
            .statusCode(201)
            .extract()
            .path("balance_id");
    int postings = 40;
    try (ExecutorService pool = Executors.newFixedThreadPool(8)) {
      List<Future<?>> done = new ArrayList<>();
      for (int i = 0; i < postings; i++) {
        done.add(
            pool.submit(() ->
                json()
                    .body(
                        Map.of(
                            "amount",
                            2.5,
                            "precision",
                            100,
                            "currency",
                            "USD",
                            "reference",
                            "ref_" + UUID.randomUUID(),
                            "description",
                            "fee",
                            "source",
                            "@World",
                            "destination",
                            hot,
                            "allow_overdraft",
                            true,
                            "skip_queue",
                            true))
                    .post("/transactions")
                    .then()
                    .statusCode(201)));
      }
      for (Future<?> f : done) {
        f.get();
      }
    }
    as().get("/balances/" + hot)
        .then()
        .statusCode(200)
        .body("balance", equalTo(postings * 250))
        .body("credit_balance", equalTo(postings * 250))
        .body("shard_count", equalTo(16));
    json()
        .body(
            Map.of(
                "filters", List.of(Map.of("field", "balance_id", "operator", "eq", "value", hot))))
        .post("/balances/filter")
        .then()
        .statusCode(200)
        .body("[0].balance", equalTo(postings * 250));
  }

  private ValidatableResponse create(Map<String, Object> body) {
    return json().body(body).post("/balances").then();
  }

  private RequestSpecification json() {
    return as().contentType(ContentType.JSON);
  }

  private RequestSpecification as() {
    return given().port(port).header("X-Jblink-Key", master);
  }
}
