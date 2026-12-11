package com.jblink.ledger;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.jblink.ledger.queue.consumer.PartitionWorker;
import io.restassured.http.ContentType;
import io.restassured.specification.RequestSpecification;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.annotation.DirtiesContext;
import tools.jackson.databind.json.JsonMapper;

/**
 * Jledger 18 (D-118.2): every ledger series the Grafana dashboards ({@code ops/grafana/dashboards})
 * and the Prometheus alert rules ({@code ops/prometheus/alerts.yml}) query is exported on {@code
 * /metrics} once the ledger has seen a little traffic, so no panel or alert silently reads nothing
 * because of a misspelt or missing metric. The SLO histograms have a bucket at each SLO.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "ledger.security.platform-admin-key=" + MonitoringMetricsIT.PLATFORM_KEY,
      "ledger.security.metrics-bearer-token=" + MonitoringMetricsIT.METRICS_TOKEN,
      "ledger.tenancy.master-key-bcrypt-cost=4",
      "ledger.queue.worker.enabled=true",
      // The chain-verify gauge exists where the hash chain runs (worker + hashchain enabled).
      "ledger.transaction.hashchain.enabled=true",
      "ledger.queue.worker.instance-id=monitoring-it",
      "ledger.queue.worker.rebalance-interval=300ms"
    })
@Import(com.jblink.ledger.testsupport.LedgerContainersConfiguration.class)
@DirtiesContext
class MonitoringMetricsIT {

  static final String PLATFORM_KEY = "platform-it-key-monitoring-0123";
  static final String METRICS_TOKEN = "metrics-it-token-monitoring-5e1a";

  /** The ops configuration, relative to the module directory tests run in. */
  static final Path OPS = Path.of("..", "ops");

  /**
   * Series that only exist once their event has happened: a lock timed out, a hot pair contended, a
   * balance was converted to hot. The panels show "no data" until then, which is accurate.
   */
  static final Set<String> ON_FIRST_EVENT =
      Set.of(
          "ledger_lock_failed_total",
          "ledger_hotpairs_contention_total",
          "ledger_balance_shard_skew");

  static final Pattern SERIES = Pattern.compile("\\b(ledger_[a-z0-9_]+)");

  @LocalServerPort int port;
  @Autowired PartitionWorker worker;

  @Test
  void everyLedgerSeriesTheDashboardsAndAlertsQueryIsExported() throws IOException {
    await().atMost(Duration.ofSeconds(10)).until(() -> worker.heldPartitions().size() == 20);
    String master = TestTenants.create(port, PLATFORM_KEY).get("master_key");
    String ledger =
        as(master)
            .body(Map.of("name", "monitoring"))
            .post("/ledgers")
            .then()
            .statusCode(201)
            .extract()
            .path("ledger_id");
    String src = balance(master, ledger);
    String dst = balance(master, ledger);
    as(master)
        .body(transfer("sync_" + UUID.randomUUID(), src, dst, true))
        .post("/transactions")
        .then()
        .statusCode(201);
    String queued = "queued_" + UUID.randomUUID();
    as(master).body(transfer(queued, src, dst, false)).post("/transactions").then().statusCode(201);
    await()
        .atMost(Duration.ofSeconds(20))
        .until(() ->
            as(master).get("/transactions/reference/" + queued + "_q").then().extract().statusCode()
                == 200);

    Set<String> queried = queriedSeries();
    assertThat(queried).as("series found in the ops files").hasSizeGreaterThan(15);

    await()
        .atMost(Duration.ofSeconds(10))
        .untilAsserted(() -> {
          String scrape = scrape();
          Set<String> missing = new TreeSet<>();
          for (String series : queried) {
            if (!ON_FIRST_EVENT.contains(series)
                && !Pattern.compile("(?m)^" + series + "[{ ]").matcher(scrape).find()) {
              missing.add(series);
            }
          }
          assertThat(missing).as("queried by ops/ but not on /metrics").isEmpty();
          assertThat(scrape)
              .containsPattern(
                  "ledger_transaction_duration_seconds_bucket\\{path=\"direct\",le=\"0\\.15\"\\}")
              .containsPattern(
                  "ledger_queue_end_to_end_duration_seconds_bucket\\{[^}]*le=\"2\\.0\"");
        });
  }

  /** The ledger series in the PromQL ({@code expr}) of the alert rules and the dashboards. */
  static Set<String> queriedSeries() throws IOException {
    Set<String> names = new TreeSet<>();
    collect(
        new org.yaml.snakeyaml.Yaml().load(Files.readString(OPS.resolve("prometheus/alerts.yml"))),
        names);
    try (Stream<Path> dashboards = Files.list(OPS.resolve("grafana/dashboards"))) {
      for (Path d : dashboards.filter(p -> p.toString().endsWith(".json")).toList()) {
        collect(JsonMapper.shared().readValue(Files.readString(d), Object.class), names);
      }
    }
    return names;
  }

  /** Walks parsed YAML or JSON and adds the ledger series of every {@code expr} value. */
  private static void collect(Object node, Set<String> names) {
    if (node instanceof Map<?, ?> map) {
      map.forEach((k, v) -> {
        if ("expr".equals(k) && v instanceof String expr) {
          Matcher s = SERIES.matcher(expr);
          while (s.find()) {
            names.add(s.group(1));
          }
        } else {
          collect(v, names);
        }
      });
    } else if (node instanceof List<?> list) {
      list.forEach(v -> collect(v, names));
    }
  }

  private String scrape() {
    return given()
        .port(port)
        .header("Authorization", "Bearer " + METRICS_TOKEN)
        .get("/metrics")
        .then()
        .statusCode(200)
        .extract()
        .asString();
  }

  private String balance(String master, String ledger) {
    return as(master)
        .body(Map.of("ledger_id", ledger, "currency", "USD"))
        .post("/balances")
        .then()
        .statusCode(201)
        .extract()
        .path("balance_id");
  }

  private static Map<String, Object> transfer(
      String reference, String source, String destination, boolean sync) {
    Map<String, Object> body = new HashMap<>();
    body.put("amount", 1);
    body.put("precision", 100);
    body.put("currency", "USD");
    body.put("reference", reference);
    body.put("description", "monitoring");
    body.put("source", source);
    body.put("destination", destination);
    body.put("allow_overdraft", true);
    if (sync) {
      body.put("skip_queue", true);
    }
    return body;
  }

  private RequestSpecification as(String master) {
    return given().port(port).header("X-Jblink-Key", master).contentType(ContentType.JSON);
  }
}
