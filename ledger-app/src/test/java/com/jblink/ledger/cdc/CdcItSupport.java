package com.jblink.ledger.cdc;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;

import com.jblink.ledger.testsupport.LedgerContainers;
import io.restassured.http.ContentType;
import io.restassured.path.json.JsonPath;
import io.restassured.specification.RequestSpecification;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** The app wired to a {@link CdcStack}, plus the HTTP calls the CDC ITs make. */
abstract class CdcItSupport {

  static final String PLATFORM_KEY = "platform-it-key-cdc-kafka-0123456789";

  static CdcStack stack;

  @LocalServerPort int port;

  String tenantId;
  String master;
  String src;
  String dst;

  @DynamicPropertySource
  static void cdcProperties(DynamicPropertyRegistry registry) {
    if (stack == null) {
      stack = new CdcStack();
      stack.startDatabaseAndKafka();
    }
    registry.add("spring.datasource.url", stack::jdbcUrl);
    registry.add("spring.datasource.username", () -> LedgerContainers.APP_USER);
    registry.add("spring.datasource.password", () -> LedgerContainers.APP_PASSWORD);
    registry.add("spring.datasource.hikari.maximum-pool-size", () -> "8");
    registry.add("ledger.datasource.admin.maximum-pool-size", () -> "2");
    registry.add("ledger.datasource.admin.username", () -> LedgerContainers.ADMIN_USER);
    registry.add("ledger.datasource.admin.password", () -> LedgerContainers.ADMIN_PASSWORD);
    registry.add("spring.data.redis.url", LedgerContainers::redisUrl);
    registry.add("spring.flyway.user", () -> LedgerContainers.OWNER_USER);
    registry.add("spring.flyway.password", () -> CdcStack.OWNER_PASSWORD);
    for (Map.Entry<String, String> p : LedgerContainers.flywayPlaceholders().entrySet()) {
      registry.add("spring.flyway.placeholders." + p.getKey(), p::getValue);
    }
    registry.add("ledger.security.platform-admin-key", () -> PLATFORM_KEY);
    registry.add("ledger.tenancy.master-key-bcrypt-cost", () -> "4");
  }

  @AfterAll
  static void stopStack() {
    if (stack != null) {
      stack.close();
      stack = null;
    }
  }

  /** A tenant with a ledger and two balances (three events: ledger and balances created). */
  void newTenant() {
    JsonPath created =
        given()
            .port(port)
            .header("X-Platform-Key", PLATFORM_KEY)
            .contentType(ContentType.JSON)
            .body(Map.of("name", "cdc-" + UUID.randomUUID()))
            .post("/admin/tenants")
            .then()
            .statusCode(201)
            .extract()
            .jsonPath();
    tenantId = created.getString("tenant_id");
    master = created.getString("master_key");
    String ledger =
        as().body(Map.of("name", "ops"))
            .post("/ledgers")
            .then()
            .statusCode(201)
            .extract()
            .path("ledger_id");
    src = balance(ledger);
    dst = balance(ledger);
  }

  String pay() {
    Map<String, Object> body = new HashMap<>();
    body.put("amount", 1);
    body.put("precision", 100);
    body.put("currency", "USD");
    body.put("reference", "cdc_" + UUID.randomUUID());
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

  /** Every event of the tenant from {@code GET /events}, paged by cursor: event_id by seq order. */
  List<FeedEvent> feed() {
    List<FeedEvent> all = new ArrayList<>();
    long cursor = 0;
    while (true) {
      JsonPath page =
          as().get("/events?limit=100&after=" + cursor).then().statusCode(200).extract().jsonPath();
      List<Map<String, Object>> events = page.getList("events");
      for (Map<String, Object> e : events) {
        all.add(
            new FeedEvent(
                (String) e.get("event_id"),
                ((Number) e.get("seq")).longValue(),
                (String) e.get("type")));
      }
      if (events.isEmpty()) {
        return all;
      }
      cursor = page.getLong("next_cursor");
    }
  }

  /** The feed has seq 1..n with no gap or repeat. */
  static void assertGapFree(List<FeedEvent> feed) {
    for (int i = 0; i < feed.size(); i++) {
      assertThat(feed.get(i).seq()).as("seq at position %d", i).isEqualTo(i + 1L);
    }
  }

  /** Polls until every feed event was processed by the consumer, or fails after {@code timeout}. */
  static void awaitAll(DedupingEventConsumer consumer, List<FeedEvent> feed, Duration timeout) {
    Instant deadline = Instant.now().plus(timeout);
    while (Instant.now().isBefore(deadline)) {
      consumer.poll();
      if (feed.stream().allMatch(e -> consumer.processed().containsKey(e.eventId()))) {
        return;
      }
    }
    List<Long> missing =
        feed.stream()
            .filter(e -> !consumer.processed().containsKey(e.eventId()))
            .map(FeedEvent::seq)
            .toList();
    throw new AssertionError("events missing on Kafka after " + timeout + ": seqs " + missing);
  }

  RequestSpecification as() {
    return given().port(port).header("X-Jblink-Key", master).contentType(ContentType.JSON);
  }

  private String balance(String ledger) {
    return as().body(Map.of("ledger_id", ledger, "currency", "USD"))
        .post("/balances")
        .then()
        .statusCode(201)
        .extract()
        .path("balance_id");
  }

  record FeedEvent(String eventId, long seq, String type) {}
}
