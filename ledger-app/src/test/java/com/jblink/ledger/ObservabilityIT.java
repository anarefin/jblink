package com.jblink.ledger;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasKey;
import static org.hamcrest.Matchers.not;

import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.service.metrics.LedgerMetrics;
import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import io.micrometer.core.instrument.MeterRegistry;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SpanExporter;
import io.restassured.http.ContentType;
import io.restassured.response.ValidatableResponse;
import java.time.Duration;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.health.actuate.endpoint.HealthEndpointGroup;
import org.springframework.boot.health.actuate.endpoint.HealthEndpointGroups;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Ticket 05 end to end: the {@code /metrics} bearer token (07 §7), metric conventions, traces,
 * structured logs with request, tenant and trace IDs, no secrets in logs, and health groups (09
 * §2). Ports the scenarios of Jblink {@code api/middleware/metrics_security_test.go} and {@code
 * api/api_logging_test.go} over HTTP.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "ledger.security.metrics-bearer-token=" + ObservabilityIT.METRICS_TOKEN,
      "ledger.security.platform-admin-key=" + ObservabilityIT.PLATFORM_KEY,
      "ledger.tenancy.at-rest-encryption-key=AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8=",
      "ledger.tenancy.master-key-bcrypt-cost=4",
      "management.tracing.sampling.probability=1.0"
    })
@Import({LedgerContainersConfiguration.class, ObservabilityIT.CapturingSpans.class})
@ExtendWith(OutputCaptureExtension.class)
class ObservabilityIT {

  static final String METRICS_TOKEN = "metrics-it-token-6b1f0c";
  static final String PLATFORM_KEY = "platform-it-key-observability";
  static final String TRACE_ID = "4bf92f3577b34da6a3ce929d0e0e4736";

  @LocalServerPort int port;

  @Autowired MeterRegistry registry;

  @Autowired CapturingSpans spans;

  @Autowired HealthEndpointGroups healthGroups;

  // --- /metrics (07 §7) ---

  @Test
  void metricsWithoutATokenIs401TokenRequired() {
    assertError(given().port(port).get("/metrics").then(), 401, "AUTH_METRICS_TOKEN_REQUIRED");
    assertError(
        given().port(port).get("/actuator/prometheus").then(), 401, "AUTH_METRICS_TOKEN_REQUIRED");
  }

  @Test
  void trailingSlashAndSubPathsOfTheScrapeStillNeedTheMetricsToken() {
    for (String path :
        List.of(
            "/metrics/",
            "/metrics/anything",
            "/actuator/prometheus/",
            "/actuator/prometheus/anything")) {
      assertError(given().port(port).get(path).then(), 401, "AUTH_METRICS_TOKEN_REQUIRED");
    }
  }

  @Test
  void actuatorPathsOtherThanTheProbesAre403WhateverCredentialsAreSent() {
    String[] t = createTenant();
    for (String path :
        List.of(
            "/actuator",
            "/actuator/",
            "/actuator/env",
            "/actuator/beans",
            "/actuator/health/",
            "/actuator/health/db",
            "/actuator/health/redis",
            "/actuator/health/readiness/db")) {
      assertError(given().port(port).get(path).then(), 403, "AUTH_INSUFFICIENT_PERMISSIONS");
      assertError(
          given().port(port).header("X-Jblink-Key", t[1]).get(path).then(),
          403,
          "AUTH_INSUFFICIENT_PERMISSIONS");
      assertError(
          given().port(port).header("Authorization", "Bearer " + METRICS_TOKEN).get(path).then(),
          403,
          "AUTH_INSUFFICIENT_PERMISSIONS");
    }
  }

  @Test
  void metricsWithAWrongTokenIs401InvalidBearerToken() {
    assertError(
        given().port(port).header("Authorization", "Bearer wrong").get("/metrics").then(),
        401,
        "AUTH_INVALID_BEARER_TOKEN");
  }

  @Test
  void aTokenInTheQueryStringIsNotAccepted() {
    assertError(
        given().port(port).get("/metrics?access_token=" + METRICS_TOKEN).then(),
        401,
        "AUTH_METRICS_TOKEN_REQUIRED");
  }

  @Test
  void theRightTokenScrapesHttpJvmAndHikariMetrics() {
    given().port(port).get("/").then().statusCode(200);

    for (String path : List.of("/metrics", "/actuator/prometheus")) {
      given()
          .port(port)
          .header("Authorization", "Bearer " + METRICS_TOKEN)
          .get(path)
          .then()
          .statusCode(200)
          .contentType(containsString("text/plain"))
          .body(containsString("http_server_requests_seconds_count"))
          .body(containsString("jvm_memory_used_bytes"))
          .body(containsString("hikaricp_connections"));
    }
  }

  @Test
  void ledgerMetricsCarryNoTenantTagByDefault() throws Exception {
    TenantContext.callAs(
        "tnt_metrics_probe",
        () -> {
          registry.counter("ledger.observability.probe.total", "tenant", "tnt_raw_tag").increment();
          LedgerMetrics.counter(registry, "ledger.observability.helper.total").increment();
          return null;
        });

    String scrape = scrape();
    assertThat(scrape)
        .contains("ledger_observability_probe_total")
        .contains("ledger_observability_helper_total")
        .doesNotContain("tnt_raw_tag")
        .doesNotContain("tnt_metrics_probe");
  }

  // --- tracing (09 §2) ---

  @Test
  void aRequestIsTracedAcrossHttpAndJdbcWithW3cPropagation() {
    String[] t = createTenant();

    given()
        .port(port)
        .header("X-Jblink-Key", t[1])
        .header("traceparent", "00-" + TRACE_ID + "-00f067aa0ba902b7-01")
        .get("/test-probe/tenant")
        .then()
        .statusCode(200);

    await()
        .atMost(Duration.ofSeconds(20))
        .untilAsserted(() -> {
          List<SpanData> trace =
              spans.spans.stream().filter(s -> s.getTraceId().equals(TRACE_ID)).toList();
          assertThat(trace)
              .anySatisfy(s -> assertThat(s.getName()).containsIgnoringCase("/test-probe/tenant"));
          assertThat(trace).anySatisfy(s -> assertThat(s.getName()).isIn("query", "result-set"));
        });
  }

  // --- logs (09 §2, api_logging_test.go) ---

  @Test
  void aRequestsLogLinesCarryItsRequestIdTenantPrincipalAndTraceIds(CapturedOutput output) {
    String[] t = createTenant();
    String requestId = "req-" + UUID.randomUUID();

    given()
        .port(port)
        .header("X-Jblink-Key", t[1])
        .header("X-Request-Id", requestId)
        .get("/test-probe/tenant?token=secret-query-value&limit=20")
        .then()
        .statusCode(200);

    List<JsonNode> lines =
        await()
            .atMost(Duration.ofSeconds(5))
            .until(() -> jsonLines(output, requestId), l -> !l.isEmpty());
    assertThat(lines)
        .allSatisfy(line -> {
          assertThat(line.path("tenant_id").asString()).isEqualTo(t[0]);
          assertThat(line.path("principal").asString()).isEqualTo("master_key");
          assertThat(line.path("trace_id").asString()).matches("[0-9a-f]{32}");
          assertThat(line.path("span_id").asString()).matches("[0-9a-f]{16}");
        });
    assertThat(lines)
        .anySatisfy(
            line -> assertThat(line.path("message").asString()).contains("/test-probe/tenant"));
    assertThat(output.getAll()).doesNotContain("secret-query-value");
  }

  @Test
  void noCredentialEverReachesTheLogs(CapturedOutput output) {
    String[] t = createTenant();
    String apiKey = "jblink_" + UUID.randomUUID().toString().replace("-", "");

    given()
        .port(port)
        .header("X-Jblink-Key", t[1])
        .get("/test-probe/tenant")
        .then()
        .statusCode(200);
    given().port(port).header("X-Jblink-Key", t[1] + "x").get("/test-probe/tenant");
    given().port(port).header("X-Jblink-Key", apiKey).get("/test-probe/tenant");
    given().port(port).header("Authorization", "Bearer " + apiKey).get("/test-probe/tenant");
    given().port(port).header("Authorization", "Bearer " + METRICS_TOKEN).get("/metrics");
    given().port(port).header("Authorization", "Bearer " + METRICS_TOKEN + "x").get("/metrics");

    assertThat(output.getAll())
        .contains("auth_failure")
        .doesNotContain(t[1])
        // The whole secret segment: base64url itself contains '_', so never split on the last one.
        .doesNotContain(
            com.jblink.ledger.service.domain.MasterKey.parse(t[1]).orElseThrow().secret())
        .doesNotContain(apiKey)
        .doesNotContain(METRICS_TOKEN)
        .doesNotContain(PLATFORM_KEY);
  }

  // --- health (09 §2) ---

  @Test
  void readinessCoversTheDatabaseAndRedisButNotTypesenseWhenSearchIsOff() {
    HealthEndpointGroup readiness = healthGroups.get("readiness");
    assertThat(readiness.isMember("db")).isTrue();
    assertThat(readiness.isMember("redis")).isTrue();
    assertThat(readiness.isMember("typesense")).isFalse();
  }

  @Test
  void anonymousProbesSeeOnlyTheAggregateStatus() {
    for (String path : List.of("/actuator/health", "/actuator/health/liveness")) {
      given()
          .port(port)
          .get(path)
          .then()
          .statusCode(200)
          .body("status", equalTo("UP"))
          .body("$", not(hasKey("components")));
    }
    given()
        .port(port)
        .get("/actuator/health/readiness")
        .then()
        .statusCode(200)
        .body("status", equalTo("UP"))
        .body("$", not(hasKey("components")))
        .body(not(containsString("redis")))
        .body(not(containsString("db")));
    given().port(port).get("/health").then().statusCode(200).body("status", equalTo("UP"));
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

  private static List<JsonNode> jsonLines(CapturedOutput output, String requestId) {
    JsonMapper json = JsonMapper.builder().build();
    return output
        .getOut()
        .lines()
        .filter(l -> l.startsWith("{") && l.contains(requestId))
        .map(json::readTree)
        .filter(n -> requestId.equals(n.path("request_id").asString()))
        .toList();
  }

  /** {tenant_id, master_key}. */
  private String[] createTenant() {
    ValidatableResponse r =
        given()
            .port(port)
            .header("X-Platform-Key", PLATFORM_KEY)
            .contentType(ContentType.JSON)
            .body(Map.of("name", "obs-" + UUID.randomUUID()))
            .post("/admin/tenants")
            .then()
            .statusCode(201);
    return new String[] {r.extract().path("tenant_id"), r.extract().path("master_key")};
  }

  private static void assertError(ValidatableResponse response, int status, String code) {
    response
        .statusCode(status)
        .contentType(ContentType.JSON)
        .body("error_detail.code", equalTo(code));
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
