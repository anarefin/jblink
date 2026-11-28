package com.jblink.ledger;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.stubbing.Scenario;
import com.github.tomakehurst.wiremock.verification.LoggedRequest;
import com.jblink.ledger.common.util.RedisKeys;
import com.jblink.ledger.integration.webhook.WebhookSigner;
import com.jblink.ledger.queue.webhook.WebhookStream;
import com.jblink.ledger.testsupport.LedgerContainers;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.restassured.http.ContentType;
import io.restassured.path.json.JsonPath;
import io.restassured.specification.RequestSpecification;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.redisson.api.RedissonClient;
import org.redisson.api.stream.StreamMessageId;
import org.redisson.api.stream.StreamRangeArgs;
import org.redisson.client.codec.StringCodec;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.annotation.DirtiesContext;

/**
 * Ticket 26 end to end, api and worker in one process with PG, Redis and WireMock as each tenant's
 * webhook receiver (10 §4 "queued lifecycle with webhook signature verification"; 08 §1, 07 §3,
 * §9). The receiver verifies every delivery's HMAC with the tenant's own secret.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "ledger.security.platform-admin-key=" + WebhookDeliveryIT.PLATFORM_KEY,
      "ledger.tenancy.master-key-bcrypt-cost=4",
      "ledger.tenancy.at-rest-encryption-key=AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8=",
      "ledger.queue.worker.enabled=true",
      "ledger.queue.worker.instance-id=webhook-it",
      "ledger.queue.delayed.move-interval=100ms",
      "ledger.webhook.max-attempts=3",
      "ledger.webhook.backoff-base=100ms",
      "ledger.webhook.backoff-max=200ms"
    })
@Import({com.jblink.ledger.testsupport.LedgerContainersConfiguration.class, LoopbackOutbound.class})
@DirtiesContext
@ExtendWith(OutputCaptureExtension.class)
class WebhookDeliveryIT {

  static final String PLATFORM_KEY = "platform-it-key-webhooks-0123456789";
  static final WireMockServer RECEIVER = new WireMockServer(options().dynamicPort());

  static {
    RECEIVER.start();
  }

  @AfterAll
  static void stopReceiver() {
    RECEIVER.stop();
  }

  @LocalServerPort int port;
  @Autowired MeterRegistry meters;
  @Autowired RedissonClient redisson;

  record TestTenant(String id, String master, String path, @Nullable String secret) {}

  // 10 §4 phase 4 exit: a queued transfer's whole lifecycle reaches the tenant signed with its
  // secret: transaction.queued for the parent, then transaction.applied for its queue copy.
  @Test
  void aQueuedLifecycleIsDeliveredSignedWithTheTenantsSecret() {
    TestTenant a = tenant("whsec_lifecycle", Map.of("X-Tenant", "lifecycle"));
    accept(a.path());
    String ledger = ledger(a);
    String src = balance(a, ledger);
    String dst = balance(a, ledger);
    String reference = "wh_" + UUID.randomUUID();

    String parent =
        as(a)
            .body(queued(reference, src, dst))
            .post("/transactions")
            .then()
            .statusCode(201)
            .extract()
            .path("transaction_id");

    List<LoggedRequest> requests =
        await()
            .atMost(Duration.ofSeconds(30))
            .until(() -> received(a.path()), r -> events(r).contains("transaction.applied"));
    assertThat(events(requests))
        .contains("ledger.created", "balance.created", "transaction.queued", "transaction.applied");
    for (LoggedRequest r : requests) {
      assertSignedBy(r, "whsec_lifecycle");
      assertThat(r.getHeader("X-Tenant")).isEqualTo("lifecycle");
    }
    JsonPath queuedBody = body(requests, "transaction.queued");
    assertThat(queuedBody.getString("data.transaction_id")).isEqualTo(parent);
    assertThat(queuedBody.getString("data.status")).isEqualTo("QUEUED");
    JsonPath applied = body(requests, "transaction.applied");
    assertThat(applied.getString("data.reference")).isEqualTo(reference + "_q");
    assertThat(applied.getString("data.parent_transaction")).isEqualTo(parent);
    assertThat(applied.getString("data.status")).isEqualTo("APPLIED");
    assertThat(applied.getLong("data.precise_amount")).isEqualTo(100L);
  }

  // 07 §3: each tenant's events go only to its own URL, with its own headers and secret.
  @Test
  void eachTenantsEventsGoOnlyToItsOwnUrlWithItsOwnHeadersAndSecret() {
    TestTenant a = tenant("whsec_tenant_a", Map.of("X-Tenant", "a"));
    TestTenant b = tenant("whsec_tenant_b", Map.of("X-Tenant", "b"));
    accept(a.path());
    accept(b.path());

    String ledgerA = ledger(a);
    String ledgerB = ledger(b);

    await().atMost(Duration.ofSeconds(20)).until(() -> received(a.path()).size() >= 1);
    await().atMost(Duration.ofSeconds(20)).until(() -> received(b.path()).size() >= 1);
    assertThat(received(a.path()))
        .allSatisfy(r -> {
          assertSignedBy(r, "whsec_tenant_a");
          assertThat(r.getHeader("X-Tenant")).isEqualTo("a");
          assertThat(r.getBodyAsString()).contains(ledgerA).doesNotContain(ledgerB);
        });
    assertThat(received(b.path()))
        .allSatisfy(r -> {
          assertSignedBy(r, "whsec_tenant_b");
          assertThat(r.getHeader("X-Tenant")).isEqualTo("b");
          assertThat(r.getBodyAsString()).contains(ledgerB).doesNotContain(ledgerA);
        });
  }

  // 08 §1: a non-2xx answer is retried with backoff; every attempt carries the same body.
  @Test
  void aFailedDeliveryIsRetriedWithTheSameBodyUntilItSucceeds() {
    TestTenant a = tenant("whsec_retry", Map.of());
    RECEIVER.stubFor(
        post(urlPathEqualTo(a.path()))
            .inScenario(a.path())
            .whenScenarioStateIs(Scenario.STARTED)
            .willReturn(aResponse().withStatus(500))
            .willSetStateTo("second"));
    RECEIVER.stubFor(
        post(urlPathEqualTo(a.path()))
            .inScenario(a.path())
            .whenScenarioStateIs("second")
            .willReturn(aResponse().withStatus(502))
            .willSetStateTo("up"));
    RECEIVER.stubFor(
        post(urlPathEqualTo(a.path()))
            .inScenario(a.path())
            .whenScenarioStateIs("up")
            .willReturn(aResponse().withStatus(200)));
    double delivered = count(WebhookStream.DELIVERY_METRIC, WebhookStream.DELIVERED);
    double retried = count(WebhookStream.DELIVERY_METRIC, WebhookStream.RETRIED);

    ledger(a);

    List<LoggedRequest> attempts =
        await().atMost(Duration.ofSeconds(20)).until(() -> received(a.path()), r -> r.size() >= 3);
    assertThat(attempts).hasSize(3);
    assertThat(attempts.stream().map(LoggedRequest::getBodyAsString).distinct()).hasSize(1);
    await()
        .atMost(Duration.ofSeconds(5))
        .untilAsserted(() -> {
          assertThat(count(WebhookStream.DELIVERY_METRIC, WebhookStream.DELIVERED))
              .isGreaterThanOrEqualTo(delivered + 1);
          assertThat(count(WebhookStream.DELIVERY_METRIC, WebhookStream.RETRIED))
              .isGreaterThanOrEqualTo(retried + 2);
        });
  }

  // 08 §1: after the last attempt the delivery is dead-lettered and counted.
  @Test
  void aDeliveryThatKeepsFailingIsDeadLetteredAfterTheLastAttempt(CapturedOutput output) {
    TestTenant a = tenant("whsec_down", Map.of());
    RECEIVER.stubFor(post(urlPathEqualTo(a.path())).willReturn(aResponse().withStatus(503)));
    double failed = meters.counter(WebhookStream.FAILED_METRIC).count();

    String ledger = ledger(a);

    await()
        .atMost(Duration.ofSeconds(20))
        .until(() ->
            deadLetters(a.id()).stream().anyMatch(e -> e.get(WebhookStream.BODY).contains(ledger)));
    assertThat(received(a.path())).hasSize(3);
    assertThat(deadLetters(a.id()))
        .anySatisfy(e -> {
          assertThat(e).containsEntry(WebhookStream.EVENT, "ledger.created");
          assertThat(e).containsEntry(WebhookStream.ATTEMPT, "3");
          assertThat(e).containsEntry(WebhookStream.ERROR, "HTTP 503");
        });
    assertThat(meters.counter(WebhookStream.FAILED_METRIC).count())
        .isGreaterThanOrEqualTo(failed + 1);
    // 09 §2: delivery logs carry tenant, event and outcome only; never the secret or the body.
    assertThat(output.getAll())
        .contains("outcome=dead_lettered")
        .doesNotContain("whsec_down")
        .doesNotContain("\"data\":{\"ledger_id\":\"" + ledger);
  }

  // A tenant without a webhook_url: the outbox rows complete, nothing is sent, nothing fails.
  @Test
  void aTenantWithoutAWebhookUrlCompletesItsEventsWithoutAnyCall() {
    Map<String, String> created = TestTenants.create(port, PLATFORM_KEY);
    TestTenant none = new TestTenant(created.get("tenant_id"), created.get("master_key"), "", null);
    double failed = meters.counter(WebhookStream.FAILED_METRIC).count();
    int before = RECEIVER.getAllServeEvents().size();

    String ledger = ledger(none);

    await()
        .atMost(Duration.ofSeconds(20))
        .until(() -> "completed".equals(outboxStatus(none.id(), ledger)));
    assertThat(RECEIVER.getAllServeEvents()).hasSize(before);
    assertThat(meters.counter(WebhookStream.FAILED_METRIC).count()).isEqualTo(failed);
  }

  private TestTenant tenant(String secret, Map<String, String> headers) {
    String path = "/hooks/" + UUID.randomUUID();
    Map<String, Object> body = new HashMap<>();
    body.put("name", "webhooks-" + UUID.randomUUID());
    body.put("webhook_url", "http://localhost:" + RECEIVER.port() + path);
    body.put("webhook_secret", secret);
    body.put("webhook_headers", headers);
    JsonPath created =
        given()
            .port(port)
            .header("X-Platform-Key", PLATFORM_KEY)
            .contentType(ContentType.JSON)
            .body(body)
            .post("/admin/tenants")
            .then()
            .statusCode(201)
            .extract()
            .jsonPath();
    return new TestTenant(
        created.getString("tenant_id"), created.getString("master_key"), path, secret);
  }

  private static void accept(String path) {
    RECEIVER.stubFor(post(urlPathEqualTo(path)).willReturn(aResponse().withStatus(200)));
  }

  private static List<LoggedRequest> received(String path) {
    return RECEIVER.getAllServeEvents().stream()
        .map(e -> e.getRequest())
        .filter(r -> r.getUrl().equals(path))
        .sorted((x, y) -> x.getLoggedDate().compareTo(y.getLoggedDate()))
        .map(LoggedRequest.class::cast)
        .toList();
  }

  private static List<String> events(List<LoggedRequest> requests) {
    return requests.stream()
        .map(r -> JsonPath.from(r.getBodyAsString()).getString("event"))
        .toList();
  }

  private static JsonPath body(List<LoggedRequest> requests, String event) {
    return requests.stream()
        .map(r -> JsonPath.from(r.getBodyAsString()))
        .filter(j -> event.equals(j.getString("event")))
        .findFirst()
        .orElseThrow();
  }

  /** The receiver's check (07 §9): recompute the HMAC over timestamp + "." + raw body. */
  private static void assertSignedBy(LoggedRequest request, String secret) {
    String timestamp = request.getHeader(WebhookSigner.TIMESTAMP_HEADER);
    String signature = request.getHeader(WebhookSigner.SIGNATURE_HEADER);
    assertThat(timestamp).isNotBlank();
    assertThat(signature).isNotBlank();
    assertThat(
            WebhookSigner.verify(
                secret, Long.parseLong(timestamp), request.getBodyAsString(), signature))
        .as("signature of %s", request.getUrl())
        .isTrue();
  }

  private List<Map<String, String>> deadLetters(String tenantId) {
    return redisson
        .<String, String>getStream(RedisKeys.Global.webhookDeadLetters(), StringCodec.INSTANCE)
        .range(StreamRangeArgs.startId(StreamMessageId.MIN).endId(StreamMessageId.MAX))
        .values()
        .stream()
        .filter(e -> tenantId.equals(e.get(WebhookStream.TENANT_ID)))
        .toList();
  }

  private double count(String metric, String outcome) {
    Counter c = meters.find(metric).tag("outcome", outcome).counter();
    return c == null ? 0 : c.count();
  }

  private static @Nullable String outboxStatus(String tenantId, String aggregateId) {
    try (Connection c = LedgerContainers.superuserConnection();
        PreparedStatement ps =
            c.prepareStatement(
                "SELECT status FROM ledger.outbox_events WHERE tenant_id = ?"
                    + " AND event_type = 'WEBHOOK' AND aggregate_id = ?")) {
      ps.setString(1, tenantId);
      ps.setString(2, aggregateId);
      try (ResultSet rs = ps.executeQuery()) {
        return rs.next() ? rs.getString(1) : null;
      }
    } catch (SQLException e) {
      throw new IllegalStateException(e);
    }
  }

  private String ledger(TestTenant t) {
    return as(t)
        .body(Map.of("name", "ops"))
        .post("/ledgers")
        .then()
        .statusCode(201)
        .extract()
        .path("ledger_id");
  }

  private String balance(TestTenant t, String ledger) {
    return as(t)
        .body(Map.of("ledger_id", ledger, "currency", "USD"))
        .post("/balances")
        .then()
        .statusCode(201)
        .extract()
        .path("balance_id");
  }

  private static Map<String, Object> queued(String reference, String source, String destination) {
    Map<String, Object> body = new HashMap<>();
    body.put("amount", 1);
    body.put("precision", 100);
    body.put("currency", "USD");
    body.put("reference", reference);
    body.put("description", "webhook");
    body.put("source", source);
    body.put("destination", destination);
    body.put("allow_overdraft", true);
    return body;
  }

  private RequestSpecification as(TestTenant t) {
    return given().port(port).header("X-Jblink-Key", t.master()).contentType(ContentType.JSON);
  }
}
