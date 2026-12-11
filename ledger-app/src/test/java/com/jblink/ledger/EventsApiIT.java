package com.jblink.ledger;

import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.everyItem;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.notNullValue;

import io.restassured.specification.RequestSpecification;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistrar;

/**
 * Jledger ticket 10 over HTTP: {@code GET /events?after=<seq>&limit=&type=} (D-110.1), the ledger's
 * event feed read by cursor, under scope {@code events:read}.
 *
 * <p>The feed has one gap-free seq for the whole ledger, so this class has a database of its own
 * (nothing else writes events into it) and each test reads only after the seq it started at.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class EventsApiIT {

  static final String DATABASE = "app_eventsapiit";

  @TestConfiguration(proxyBeanMethods = false)
  static class Database {
    @Bean
    static DynamicPropertyRegistrar db() {
      return OwnDatabase.registrar(DATABASE);
    }
  }

  @LocalServerPort int port;

  /** The last seq taken before this test wrote anything. */
  long start;

  String ledger;
  String src;
  String dst;

  @BeforeEach
  void ledgerWithTwoBalances() throws SQLException {
    start = lastSeq();
    ledger =
        as().body(Map.of("name", "ops-" + UUID.randomUUID()))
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
        as().get("/events?type=transaction.applied&limit=1&after=" + start)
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
    // Without a type filter the log also holds ledger.created and balance.created, and the seq
    // has no gap: this test's first write took the next one.
    as().get("/events?after=" + start)
        .then()
        .statusCode(200)
        .body("events.type", everyItem(notNullValue()))
        .body("events[0].seq", equalTo((int) start + 1))
        .body("events[0].type", equalTo("ledger.created"))
        .body("events[0].aggregate_id", equalTo(ledger))
        .body("events[1].seq", equalTo((int) start + 2))
        .body("events[1].type", equalTo("balance.created"));
  }

  @Test
  void anEmptyPageKeepsTheCursor() {
    as().get("/events?after=1000000")
        .then()
        .statusCode(200)
        .body("events", hasSize(0))
        .body("next_cursor", equalTo(1_000_000));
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
  void theFeedNeedsEventsRead() {
    String paid = pay();

    // The reader role grants events:read.
    TestCallers.as(port, TestCallers.READER)
        .get("/events?type=transaction.applied&after=" + start)
        .then()
        .statusCode(200)
        .body("events", hasSize(1))
        .body("events[0].aggregate_id", equalTo(paid));
    // The poster role reads transactions, balances and ledgers, but not the event feed.
    TestCallers.as(port, TestCallers.POSTER)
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

  private static long lastSeq() throws SQLException {
    try (Connection c = OwnDatabase.superuser(DATABASE);
        Statement s = c.createStatement();
        ResultSet r = s.executeQuery("SELECT last_seq FROM ledger.ledger_event_counters")) {
      r.next();
      return r.getLong(1);
    }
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
    return TestCallers.as(port);
  }
}
