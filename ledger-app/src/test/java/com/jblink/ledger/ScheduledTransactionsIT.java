package com.jblink.ledger;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.equalTo;

import com.jblink.ledger.queue.consumer.PartitionWorker;
import com.jblink.ledger.queue.scheduler.DelayedMover;
import com.jblink.ledger.queue.scheduler.DelayedQueue;
import com.jblink.ledger.testsupport.MutableClock;
import io.restassured.http.ContentType;
import io.restassured.response.Response;
import io.restassured.specification.RequestSpecification;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.test.annotation.DirtiesContext;

/**
 * Ticket 18 end to end, api and worker profiles in one process, on an injected clock: a scheduled
 * transaction answers 201 SCHEDULED, waits in {@code ledger:q:delayed}, and the leader-elected
 * mover hands it to the partition worker once the clock reaches {@code scheduled_for} (03 §2, §3
 * step 6; 04 §5; ADR 0001). The context is closed afterwards so its worker and mover do not consume
 * other test classes' queues.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "ledger.security.platform-admin-key=" + ScheduledTransactionsIT.PLATFORM_KEY,
      "ledger.security.metrics-bearer-token=" + ScheduledTransactionsIT.METRICS_TOKEN,
      "ledger.tenancy.master-key-bcrypt-cost=4",
      "ledger.queue.worker.enabled=true",
      "ledger.queue.worker.rebalance-interval=300ms"
    })
@Import({
  com.jblink.ledger.testsupport.LedgerContainersConfiguration.class,
  ScheduledTransactionsIT.Clocks.class
})
@DirtiesContext
class ScheduledTransactionsIT {

  static final String PLATFORM_KEY = "platform-it-key-scheduled-0123456789";
  static final String METRICS_TOKEN = "metrics-it-token-scheduled-3e1a";

  @LocalServerPort int port;
  @Autowired PartitionWorker worker;
  @Autowired MutableClock clock;
  @Autowired RedissonClient redisson;

  String master;
  String ledger;

  @TestConfiguration(proxyBeanMethods = false)
  static class Clocks {
    /** Replaces the {@code java.time.Clock} bean: services, outbox, worker and mover read it. */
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
    await().atMost(Duration.ofSeconds(10)).until(() -> worker.heldPartitions().size() == 20);
  }

  // A transaction scheduled 2 s ahead is not applied before its time, and is applied shortly
  // after: <ref>_q APPLIED, the parent stays SCHEDULED.
  @Test
  void aScheduledTransferIsAppliedOnlyOnceItsTimeArrives() throws Exception {
    String src = balance();
    String dst = balance();
    String reference = "sched_" + UUID.randomUUID();
    Instant scheduledFor = clock.instant().plusSeconds(2).truncatedTo(ChronoUnit.SECONDS);

    String parentId =
        as().body(scheduled(reference, src, dst, scheduledFor))
            .post("/transactions")
            .then()
            .statusCode(201)
            .body("status", equalTo("SCHEDULED"))
            .body("scheduled_for", equalTo(scheduledFor.toString()))
            .extract()
            .path("transaction_id");

    await().atMost(Duration.ofSeconds(10)).until(() -> delayedHolds(parentId));
    Thread.sleep(1500); // three mover ticks, with the clock still before scheduled_for
    as().get("/transactions/reference/" + reference + "_q").then().statusCode(404);
    assertThat(delayedHolds(parentId)).isTrue();

    clock.set(scheduledFor);
    Response copy = settled(reference + "_q");
    assertThat(copy.<String>path("status")).isEqualTo("APPLIED");
    assertThat(copy.<String>path("parent_transaction")).isEqualTo(parentId);
    as().get("/transactions/" + parentId)
        .then()
        .statusCode(200)
        .body("status", equalTo("SCHEDULED"));
    as().get("/balances/" + dst).then().body("balance", equalTo(100));
    as().get("/balances/" + src).then().body("balance", equalTo(-100));
    assertThat(delayedHolds(parentId)).isFalse();
  }

  // Jblink TestEnqueue_ScheduledTransactionIsScheduledAtScheduledFor, the past case: already due at
  // acceptance, so the mover's next tick hands it on.
  @Test
  void aScheduledForInThePastIsDueOnTheNextTick() {
    String reference = "past_" + UUID.randomUUID();
    as().body(scheduled(reference, balance(), balance(), clock.instant().minusSeconds(3600)))
        .post("/transactions")
        .then()
        .statusCode(201)
        .body("status", equalTo("SCHEDULED"));

    assertThat(settled(reference + "_q").<String>path("status")).isEqualTo("APPLIED");
  }

  // 03 §3.1, D-13: scheduled_for is part of the fingerprint.
  @Test
  void aRepeatedScheduledRequestReplaysAndADifferentScheduleIsAMismatch() {
    String src = balance();
    String dst = balance();
    String reference = "replay_" + UUID.randomUUID();
    Instant scheduledFor =
        clock.instant().plus(1, ChronoUnit.HOURS).truncatedTo(ChronoUnit.SECONDS);
    String id =
        as().body(scheduled(reference, src, dst, scheduledFor))
            .post("/transactions")
            .then()
            .statusCode(201)
            .extract()
            .path("transaction_id");

    as().body(scheduled(reference, src, dst, scheduledFor))
        .post("/transactions")
        .then()
        .statusCode(200)
        .header("Idempotent-Replayed", "true")
        .body("transaction_id", equalTo(id))
        .body("status", equalTo("SCHEDULED"));
    as().body(scheduled(reference, src, dst, scheduledFor.plusSeconds(60)))
        .post("/transactions")
        .then()
        .statusCode(409)
        .body("error_detail.code", equalTo("TXN_IDEMPOTENCY_MISMATCH"));
  }

  // 03 §3 step 7 with scheduled_for: each leg is stored SCHEDULED and applied once due.
  @Test
  void aScheduledSplitAppliesEachLegOnceDue() {
    String a = balance();
    String b = balance();
    String dst = balance();
    String reference = "ssplit_" + UUID.randomUUID();
    Instant scheduledFor =
        clock.instant().plus(1, ChronoUnit.HOURS).truncatedTo(ChronoUnit.SECONDS);
    Map<String, Object> body = scheduled(reference, "", dst, scheduledFor);
    body.remove("source");
    body.put("amount", 10);
    body.put(
        "sources",
        List.of(
            Map.of("identifier", a, "distribution", "30%"),
            Map.of("identifier", b, "distribution", "left")));

    as().body(body)
        .post("/transactions")
        .then()
        .statusCode(201)
        .body("status", equalTo("SCHEDULED"));
    as().get("/transactions/reference/" + reference + "_1")
        .then()
        .statusCode(200)
        .body("status", equalTo("SCHEDULED"));

    clock.set(scheduledFor);
    assertThat(settled(reference + "_1_q").<String>path("status")).isEqualTo("APPLIED");
    assertThat(settled(reference + "_2_q").<String>path("status")).isEqualTo("APPLIED");
    as().get("/balances/" + dst).then().body("balance", equalTo(1000));
  }

  // 09 §2: the delay ZSET's depth and the mover's lag are exported.
  @Test
  void theDelayedDepthAndMoverLagAreExported() {
    await()
        .atMost(Duration.ofSeconds(10))
        .untilAsserted(() -> {
          String scrape =
              given()
                  .port(port)
                  .header("Authorization", "Bearer " + METRICS_TOKEN)
                  .get("/metrics")
                  .then()
                  .statusCode(200)
                  .extract()
                  .asString();
          assertThat(scrape)
              .containsPattern(
                  prometheus(DelayedMover.DEPTH_METRIC) + "\\{[^}]*partition=\"delayed\"")
              .containsPattern(prometheus(DelayedMover.LAG_METRIC) + "_seconds\\{");
        });
  }

  private boolean delayedHolds(String parentId) {
    return redisson
        .<String>getScoredSortedSet(DelayedQueue.KEY, StringCodec.INSTANCE)
        .readAll()
        .stream()
        .anyMatch(m -> m.contains("\"" + parentId + "\""));
  }

  private static String prometheus(String metric) {
    return metric.replace('.', '_');
  }

  private Response settled(String reference) {
    return await()
        .atMost(Duration.ofSeconds(20))
        .until(
            () -> as().get("/transactions/reference/" + reference).then().extract().response(),
            r -> r.statusCode() == 200);
  }

  private static Map<String, Object> scheduled(
      String reference, String source, String destination, Instant scheduledFor) {
    Map<String, Object> body = new HashMap<>();
    body.put("amount", 1);
    body.put("precision", 100);
    body.put("currency", "USD");
    body.put("reference", reference);
    body.put("description", "scheduled");
    body.put("source", source);
    body.put("destination", destination);
    body.put("allow_overdraft", true);
    body.put("scheduled_for", scheduledFor.toString());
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
