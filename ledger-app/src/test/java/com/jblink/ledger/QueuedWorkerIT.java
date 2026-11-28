package com.jblink.ledger;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.hasSize;

import com.jblink.ledger.queue.consumer.PartitionConsumer;
import com.jblink.ledger.queue.consumer.PartitionWorker;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SpanExporter;
import io.restassured.http.ContentType;
import io.restassured.response.Response;
import io.restassured.specification.RequestSpecification;
import java.time.Duration;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.annotation.DirtiesContext;

/**
 * Ticket 14 end to end, api and worker profiles in one process (09 §5): a queued transfer and a
 * queued split are settled by the partition worker (04 §3.3, 03 §2, §3 step 7), the consume span
 * continues the request's trace (09 §2), and operators see the partitions at {@code
 * /actuator/queues}. The context is closed afterwards so its worker does not consume other test
 * classes' streams.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "ledger.security.platform-admin-key=" + QueuedWorkerIT.PLATFORM_KEY,
      "ledger.security.metrics-bearer-token=" + QueuedWorkerIT.METRICS_TOKEN,
      "ledger.tenancy.master-key-bcrypt-cost=4",
      "ledger.queue.worker.enabled=true",
      "ledger.queue.worker.instance-id=" + QueuedWorkerIT.INSTANCE,
      "ledger.queue.worker.rebalance-interval=300ms",
      "management.tracing.sampling.probability=1.0"
    })
@Import({
  com.jblink.ledger.testsupport.LedgerContainersConfiguration.class,
  QueuedWorkerIT.CapturingSpans.class
})
@DirtiesContext
class QueuedWorkerIT {

  static final String PLATFORM_KEY = "platform-it-key-worker-0123456789";
  static final String METRICS_TOKEN = "metrics-it-token-worker-7c2d";
  static final String INSTANCE = "worker-it";
  static final String TRACE_ID = "0af7651916cd43dd8448eb211c80319c";

  @LocalServerPort int port;
  @Autowired PartitionWorker worker;
  @Autowired CapturingSpans spans;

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
    await().atMost(Duration.ofSeconds(10)).until(() -> worker.heldPartitions().size() == 20);
  }

  // A queued transfer settles: the worker writes <ref>_q APPLIED, the parent stays QUEUED, and the
  // consume span is in the accepting request's trace.
  @Test
  void theWorkerSettlesAQueuedTransferInTheRequestsTrace() {
    String src = balance();
    String dst = balance();
    String reference = "worker_" + UUID.randomUUID();

    String parentId =
        as().header("traceparent", "00-" + TRACE_ID + "-b7ad6b7169203331-01")
            .body(queued(reference, src, dst))
            .post("/transactions")
            .then()
            .statusCode(201)
            .body("status", equalTo("QUEUED"))
            .extract()
            .path("transaction_id");

    Response copy = settled(reference + "_q");
    assertThat(copy.<String>path("status")).isEqualTo("APPLIED");
    assertThat(copy.<String>path("parent_transaction")).isEqualTo(parentId);
    as().get("/transactions/" + parentId).then().statusCode(200).body("status", equalTo("QUEUED"));
    as().get("/balances/" + dst).then().statusCode(200).body("balance", equalTo(100));
    as().get("/balances/" + src).then().statusCode(200).body("balance", equalTo(-100));
    await()
        .atMost(Duration.ofSeconds(10))
        .untilAsserted(() ->
            assertThat(spans.spans)
                .anySatisfy(s -> {
                  assertThat(s.getTraceId()).isEqualTo(TRACE_ID);
                  assertThat(s.getName()).startsWith("queue consume");
                }));
  }

  // 03 §3 step 7: a queued split answers QUEUED with each leg's id, and each leg <ref>_<n> gets
  // its own <ref>_<n>_q copy on its own source's partition.
  @Test
  void aQueuedSplitSettlesEachLegThroughItsOwnQueueCopy() {
    String a = balance();
    String b = balance();
    String dst = balance();
    String reference = "qsplit_" + UUID.randomUUID();
    Map<String, Object> body = queued(reference, "", dst);
    body.remove("source");
    body.put("amount", 10);
    body.put(
        "sources",
        List.of(
            Map.of("identifier", a, "distribution", "30%"),
            Map.of("identifier", b, "distribution", "left")));

    Response answered =
        as().body(body).post("/transactions").then().statusCode(201).extract().response();

    assertThat(answered.<String>path("status")).isEqualTo("QUEUED");
    assertThat(answered.<String>path("sources[0].transaction_id")).startsWith("txn_");
    assertThat(settled(reference + "_1_q").<String>path("status")).isEqualTo("APPLIED");
    assertThat(settled(reference + "_2_q").<String>path("status")).isEqualTo("APPLIED");
    as().get("/transactions/reference/" + reference + "_1")
        .then()
        .statusCode(200)
        .body("status", equalTo("QUEUED"))
        .body("parent_transaction", equalTo(answered.<String>path("transaction_id")));
    as().get("/balances/" + a).then().body("balance", equalTo(-300));
    as().get("/balances/" + b).then().body("balance", equalTo(-700));
    as().get("/balances/" + dst).then().body("balance", equalTo(1000));
  }

  // 09 §2: /actuator/queues shows each partition's depth, lease owner, retry and dead-letter
  // counts, behind the metrics token; the worker metrics are exported.
  @Test
  void operatorsSeeThePartitionsAndTheWorkerMetrics() {
    as().body(queued("m_" + UUID.randomUUID(), balance(), balance())).post("/transactions");

    given().port(port).get("/actuator/queues").then().statusCode(401);
    given()
        .port(port)
        .header("Authorization", "Bearer " + METRICS_TOKEN)
        .get("/actuator/queues")
        .then()
        .statusCode(200)
        .body("number_of_queues", equalTo(20))
        .body("partitions", hasSize(20))
        .body("partitions[0].stream", equalTo("ledger:q:txn:1"))
        .body("partitions[0].lease_owner", equalTo(INSTANCE))
        .body("partitions[0].retry", greaterThanOrEqualTo(0))
        .body("partitions[0].dead_lettered", greaterThanOrEqualTo(0))
        .body("retry_backing_off", greaterThanOrEqualTo(0))
        .body("dlq", greaterThanOrEqualTo(0));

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
              .contains(prometheus(PartitionConsumer.PROCESSING_METRIC))
              .contains(prometheus(PartitionWorker.DEPTH_METRIC) + "{")
              .containsPattern("ledger_lock_wait_seconds_count\\{[^}]*path=\"worker\"")
              .containsPattern("ledger_transaction_duration_seconds_count\\{[^}]*path=\"queued\"");
        });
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

  private static Map<String, Object> queued(String reference, String source, String destination) {
    Map<String, Object> body = new HashMap<>();
    body.put("amount", 1);
    body.put("precision", 100);
    body.put("currency", "USD");
    body.put("reference", reference);
    body.put("description", "worker");
    body.put("source", source);
    body.put("destination", destination);
    body.put("allow_overdraft", true);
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

  /** Captures exported spans in memory, standing in for the OTLP exporter. */
  @TestConfiguration(proxyBeanMethods = false)
  static class CapturingSpans {

    final List<SpanData> spans = new CopyOnWriteArrayList<>();

    @Bean
    SpanExporter capturingSpanExporter() {
      return new SpanExporter() {
        @Override
        public CompletableResultCode export(Collection<SpanData> batch) {
          spans.addAll(batch);
          return CompletableResultCode.ofSuccess();
        }

        @Override
        public CompletableResultCode flush() {
          return CompletableResultCode.ofSuccess();
        }

        @Override
        public CompletableResultCode shutdown() {
          return CompletableResultCode.ofSuccess();
        }
      };
    }
  }
}
