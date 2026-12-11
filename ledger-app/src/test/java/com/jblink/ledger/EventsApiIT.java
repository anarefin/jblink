package com.jblink.ledger;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.everyItem;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.notNullValue;

import io.restassured.http.ContentType;
import io.restassured.specification.RequestSpecification;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;

/**
 * Jledger ticket 10 over HTTP: {@code GET /events?after=<seq>&limit=&type=} (D-110.1), the tenant's
 * event feed read by cursor, under scope {@code events:read}.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "ledger.security.platform-admin-key=" + EventsApiIT.PLATFORM_KEY,
      "ledger.tenancy.master-key-bcrypt-cost=4"
    })
@Import(com.jblink.ledger.testsupport.LedgerContainersConfiguration.class)
class EventsApiIT {

  static final String PLATFORM_KEY = "platform-it-key-events-feed-0123456";

  @LocalServerPort int port;

  String master;
  String ledger;
  String src;
  String dst;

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
    src = balance();
    dst = balance();
  }

  @Test
  void aPostedTransactionAppearsInTheFeedAndTheCursorAdvances() {
    String first = pay();
    String second = pay();

    int cursor =
        as().get("/events?type=transaction.applied&limit=1")
            .then()
            .statusCode(200)
            .body("events", hasSize(1))
            .body("events[0].type", equalTo("transaction.applied"))
            .body("events[0].aggregate_type", equalTo("transaction"))
            .body("events[0].aggregate_id", equalTo(first))
            .body("events[0].event_id", notNullValue())
            .body("events[0].occurred_at", notNullValue())
            .body("events[0].payload.event", equalTo("transaction.applied"))
            .body("events[0].payload.data.transaction_id", equalTo(first))
            .body("events[0].payload.data.status", equalTo("APPLIED"))
            .body("events[0].payload.data.precise_amount", equalTo(100))
            .extract()
            .path("next_cursor");

    as().get("/events?type=transaction.applied&after=" + cursor)
        .then()
        .statusCode(200)
        .body("events", hasSize(1))
        .body("events[0].aggregate_id", equalTo(second));
    // Without a type filter the log also holds ledger.created and balance.created.
    as().get("/events")
        .then()
        .statusCode(200)
        .body("events.type", everyItem(notNullValue()))
        .body("events[0].seq", equalTo(1))
        .body("events[0].type", equalTo("ledger.created"));
  }

  @Test
  void anEmptyPageKeepsTheCursor() {
    as().get("/events?after=1000")
        .then()
        .statusCode(200)
        .body("events", hasSize(0))
        .body("next_cursor", equalTo(1000));
  }

  @Test
  void badParametersAre400() {
    for (String query :
        List.of("limit=0", "limit=101", "limit=x", "after=-1", "after=x", "type=")) {
      as().get("/events?" + query)
          .then()
          .statusCode(400)
          .body("error_detail.code", equalTo("GEN_VALIDATION_ERROR"));
    }
  }

  @Test
  void theFeedIsTenantScopedAndNeedsEventsRead() {
    pay();
    String other = TestTenants.create(port, PLATFORM_KEY).get("master_key");
    withKey(other)
        .get("/events?type=transaction.applied")
        .then()
        .statusCode(200)
        .body("events", hasSize(0));

    String reader = apiKey(List.of("events:read"));
    withKey(reader)
        .get("/events?type=transaction.applied")
        .then()
        .statusCode(200)
        .body("events", hasSize(1));
    String txReader = apiKey(List.of("transactions:read"));
    withKey(txReader)
        .get("/events")
        .then()
        .statusCode(403)
        .body("error_detail.code", equalTo("AUTH_INSUFFICIENT_PERMISSIONS"));
  }

  private String pay() {
    Map<String, Object> body = new HashMap<>();
    body.put("amount", 1);
    body.put("precision", 100);
    body.put("currency", "USD");
    body.put("reference", "pay_" + UUID.randomUUID());
    body.put("description", "payment");
    body.put("source", src);
    body.put("destination", dst);
    body.put("allow_overdraft", true);
    body.put("skip_queue", true);
    return as().body(body)
        .post("/transactions")
        .then()
        .statusCode(201)
        .extract()
        .path("transaction_id");
  }

  private String apiKey(List<String> scopes) {
    Map<String, Object> body = new HashMap<>();
    body.put("name", "events");
    body.put("scopes", scopes);
    body.put("owner", "owner_" + UUID.randomUUID());
    body.put("expires_at", "2099-01-01T00:00:00Z");
    return as().body(body).post("/api-keys").then().statusCode(201).extract().path("key");
  }

  private String balance() {
    return as().body(Map.of("ledger_id", ledger, "currency", "USD"))
        .post("/balances")
        .then()
        .statusCode(201)
        .extract()
        .path("balance_id");
  }

  private RequestSpecification withKey(String key) {
    return given().port(port).header("X-Jblink-Key", key).contentType(ContentType.JSON);
  }

  private RequestSpecification as() {
    return withKey(master);
  }
}
