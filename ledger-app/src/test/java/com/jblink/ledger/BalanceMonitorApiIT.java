package com.jblink.ledger;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasKey;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.startsWith;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.verification.LoggedRequest;
import com.jblink.ledger.integration.webhook.WebhookSigner;
import io.restassured.http.ContentType;
import io.restassured.path.json.JsonPath;
import io.restassured.specification.RequestSpecification;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.annotation.DirtiesContext;

/**
 * Ticket 28 over HTTP (05 §4, 08 §1, §3): the {@code /balance-monitors} contract, and a monitor
 * firing end to end, from a transfer's {@code MONITOR_EVAL} row through the relay to a signed
 * {@code balance.monitor} delivery at the tenant's webhook URL. Ports Jblink {@code
 * api/balance_monitor_{e2e,trigger_api,defects_e2e}_test.go}.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "ledger.security.platform-admin-key=" + BalanceMonitorApiIT.PLATFORM_KEY,
      "ledger.tenancy.master-key-bcrypt-cost=4",
      "ledger.tenancy.at-rest-encryption-key=AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8=",
      "ledger.queue.worker.enabled=true",
      "ledger.queue.worker.instance-id=monitor-it",
      "ledger.queue.delayed.move-interval=100ms"
    })
@Import({com.jblink.ledger.testsupport.LedgerContainersConfiguration.class, LoopbackOutbound.class})
@DirtiesContext
class BalanceMonitorApiIT {

  static final String PLATFORM_KEY = "platform-it-key-monitors-0123456789";
  static final String SECRET = "whsec_monitors";
  static final WireMockServer RECEIVER = new WireMockServer(options().dynamicPort());

  static {
    RECEIVER.start();
  }

  @AfterAll
  static void stopReceiver() {
    RECEIVER.stop();
  }

  @LocalServerPort int port;

  String master;
  String path;
  String ledger;
  String watched;
  String other;

  @BeforeEach
  void tenant() {
    path = "/hooks/" + UUID.randomUUID();
    RECEIVER.stubFor(post(urlPathEqualTo(path)).willReturn(aResponse().withStatus(200)));
    Map<String, Object> body = new HashMap<>();
    body.put("name", "monitors-" + UUID.randomUUID());
    body.put("webhook_url", "http://localhost:" + RECEIVER.port() + path);
    body.put("webhook_secret", SECRET);
    master =
        given()
            .port(port)
            .header("X-Platform-Key", PLATFORM_KEY)
            .contentType(ContentType.JSON)
            .body(body)
            .post("/admin/tenants")
            .then()
            .statusCode(201)
            .extract()
            .path("master_key");
    ledger =
        as().body(Map.of("name", "ops"))
            .post("/ledgers")
            .then()
            .statusCode(201)
            .extract()
            .path("ledger_id");
    watched = balance();
    other = balance();
  }

  @Test
  void aMonitorIsCreatedWithItsPreciseValueAndNeverShowsItsCallbackUrl() {
    String id =
        as().body(monitor(watched, "balance", "<", 1000.50, 100, null))
            .post("/balance-monitors")
            .then()
            .statusCode(201)
            .body("monitor_id", startsWith("mon_"))
            .body("balance_id", equalTo(watched))
            .body("condition.precise_value", equalTo(100050))
            .body("condition.value", equalTo(1000.5f))
            .body("condition.precision", equalTo(100))
            .body("condition.field", equalTo("balance"))
            .body("condition.operator", equalTo("<"))
            .body("trigger", equalTo("edge"))
            .body("condition_state", equalTo(false))
            .body("description", equalTo("watch"))
            .body("$", not(hasKey("call_back_url")))
            .extract()
            .path("monitor_id");

    as().get("/balance-monitors/" + id)
        .then()
        .statusCode(200)
        .body("monitor_id", equalTo(id))
        .body("$", not(hasKey("call_back_url")));
    as().get("/balance-monitors")
        .then()
        .statusCode(200)
        .body("monitor_id", equalTo(List.of(id)))
        .body("[0]", not(hasKey("call_back_url")));
    as().get("/balance-monitors/balances/" + watched)
        .then()
        .statusCode(200)
        .body("monitor_id", equalTo(List.of(id)));
    as().get("/balance-monitors/balances/" + other)
        .then()
        .statusCode(200)
        .body("size()", equalTo(0));
  }

  @Test
  void aLevelMonitorHasNoConditionState() {
    as().body(monitor(watched, "balance", ">", 1, 100, "level"))
        .post("/balance-monitors")
        .then()
        .statusCode(201)
        .body("trigger", equalTo("level"))
        .body("$", not(hasKey("condition_state")));
  }

  @Test
  void invalidMonitorsAre400WithTheLegacyErrorsKey() {
    for (Map<String, Object> bad :
        List.of(
            monitor(watched, "amount", "<", 1, 100, null),
            monitor(watched, "balance", "==", 1, 100, null),
            monitor(watched, "balance", "<", 1, 100, "sometimes"),
            monitor(watched, "balance", "<", 1, 0, null),
            Map.<String, Object>of("condition", Map.of("field", "balance")))) {
      as().body(bad)
          .post("/balance-monitors")
          .then()
          .statusCode(400)
          .body("error_detail.code", equalTo("GEN_VALIDATION_ERROR"))
          .body("$", hasKey("errors"));
    }
  }

  @Test
  void aMonitorOnAnUnknownBalanceIs404BalNotFound() {
    as().body(monitor("bln_missing", "balance", "<", 1, 100, null))
        .post("/balance-monitors")
        .then()
        .statusCode(404)
        .body("error_detail.code", equalTo("BAL_NOT_FOUND"));
  }

  @Test
  void anUnknownMonitorIs404BalMonitorNotFound() {
    as().get("/balance-monitors/mon_missing")
        .then()
        .statusCode(404)
        .body("error_detail.code", equalTo("BAL_MONITOR_NOT_FOUND"));
    as().body(Map.of("description", "x"))
        .put("/balance-monitors/mon_missing")
        .then()
        .statusCode(404)
        .body("error_detail.code", equalTo("BAL_MONITOR_NOT_FOUND"));
    as().delete("/balance-monitors/mon_missing")
        .then()
        .statusCode(404)
        .body("error_detail.code", equalTo("BAL_MONITOR_NOT_FOUND"));
  }

  // 05 §4, Jblink TestBalanceMonitor_EmptyDescriptionOnPutClearsIt / _PrecisionOnlyOnPut...
  @Test
  void putIsAPartialUpdate() {
    String id = create(monitor(watched, "balance", "<", 10, 100, null));

    as().body(Map.of("condition", Map.of("operator", ">")))
        .put("/balance-monitors/" + id)
        .then()
        .statusCode(200)
        .body("message", equalTo("BalanceMonitor updated successfully"))
        .body("$", not(hasKey("precision_unchanged")));
    as().get("/balance-monitors/" + id)
        .then()
        .body("condition.operator", equalTo(">"))
        .body("description", equalTo("watch"))
        .body("condition.precise_value", equalTo(1000));

    as().body(Map.of("condition", Map.of("precision", 1000)))
        .put("/balance-monitors/" + id)
        .then()
        .statusCode(200)
        .body("precision_unchanged", equalTo(true))
        .body(
            "message",
            equalTo(
                "BalanceMonitor updated successfully. precision was left unchanged because value"
                    + " was not sent with it."));

    as().body(Map.of("description", "")).put("/balance-monitors/" + id).then().statusCode(200);
    as().get("/balance-monitors/" + id).then().body("$", not(hasKey("description")));

    as().body(Map.of("trigger", "never"))
        .put("/balance-monitors/" + id)
        .then()
        .statusCode(400)
        .body("error_detail.code", equalTo("GEN_VALIDATION_ERROR"));
  }

  @Test
  void deleteRemovesTheMonitor() {
    String id = create(monitor(watched, "balance", "<", 10, 100, null));
    as().delete("/balance-monitors/" + id)
        .then()
        .statusCode(200)
        .body("message", equalTo("BalanceMonitor deleted successfully"));
    as().get("/balance-monitors/" + id).then().statusCode(404);
  }

  // 08 §1, §3, TestBalanceMonitorEdge_EndToEnd / _WebhookPayload: three transfers take the balance
  // to -6, -12, -18; an edge monitor "balance < -10" fires once, signed, with the snapshot.
  @Test
  void anEdgeMonitorFiresOneSignedBalanceMonitorWebhookWithTheSnapshot() {
    String id = create(monitor(watched, "balance", "<", -10, 100, null));
    String level = create(monitor(watched, "balance", "<", -10, 100, "level"));
    for (int i = 0; i < 3; i++) {
      transfer(watched, other, 6);
    }

    List<JsonPath> alerts =
        await().atMost(Duration.ofSeconds(30)).until(this::monitorAlerts, a -> a.size() >= 3);
    // Give a stray duplicate time to arrive before counting.
    await().pollDelay(Duration.ofSeconds(2)).until(() -> true);
    alerts = monitorAlerts();

    List<JsonPath> edge =
        alerts.stream().filter(a -> id.equals(a.getString("data.monitor_id"))).toList();
    List<JsonPath> levels =
        alerts.stream().filter(a -> level.equals(a.getString("data.monitor_id"))).toList();
    assertThat(edge).hasSize(1);
    assertThat(levels).hasSize(2);

    JsonPath fired = edge.getFirst();
    assertThat(fired.getString("data.balance_id")).isEqualTo(watched);
    assertThat(fired.getString("data.trigger")).isEqualTo("edge");
    assertThat(fired.getBoolean("data.condition_state")).isTrue();
    assertThat(fired.getLong("data.condition.precise_value")).isEqualTo(-1000L);
    assertThat(fired.getLong("data.balance.balance")).isEqualTo(-1200L);
    assertThat(fired.getLong("data.balance.version")).isEqualTo(3L);
    assertThat(fired.prettify()).doesNotContain("call_back_url").doesNotContain("cb.example");

    for (LoggedRequest r : received()) {
      assertThat(
              WebhookSigner.verify(
                  SECRET,
                  Long.parseLong(r.getHeader(WebhookSigner.TIMESTAMP_HEADER)),
                  r.getBodyAsString(),
                  r.getHeader(WebhookSigner.SIGNATURE_HEADER)))
          .isTrue();
    }
  }

  private List<JsonPath> monitorAlerts() {
    return received().stream()
        .map(r -> JsonPath.from(r.getBodyAsString()))
        .filter(j -> "balance.monitor".equals(j.getString("event")))
        .toList();
  }

  private List<LoggedRequest> received() {
    return RECEIVER.getAllServeEvents().stream()
        .map(e -> e.getRequest())
        .filter(r -> r.getUrl().equals(path))
        .map(LoggedRequest.class::cast)
        .toList();
  }

  private String create(Map<String, Object> body) {
    return as().body(body)
        .post("/balance-monitors")
        .then()
        .statusCode(201)
        .extract()
        .path("monitor_id");
  }

  private void transfer(String source, String destination, long amount) {
    Map<String, Object> body = new HashMap<>();
    body.put("amount", amount);
    body.put("precision", 100);
    body.put("currency", "USD");
    body.put("reference", "mon_" + UUID.randomUUID());
    body.put("source", source);
    body.put("destination", destination);
    body.put("allow_overdraft", true);
    body.put("skip_queue", true);
    body.put("description", "monitor");
    as().body(body).post("/transactions").then().statusCode(201);
  }

  private static Map<String, Object> monitor(
      String balance, String field, String operator, Number value, long precision, String trigger) {
    Map<String, Object> condition = new HashMap<>();
    condition.put("field", field);
    condition.put("operator", operator);
    condition.put("value", value);
    condition.put("precision", precision);
    Map<String, Object> body = new HashMap<>();
    body.put("balance_id", balance);
    body.put("condition", condition);
    body.put("call_back_url", "https://cb.example/monitor");
    body.put("description", "watch");
    if (trigger != null) {
      body.put("trigger", trigger);
    }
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
