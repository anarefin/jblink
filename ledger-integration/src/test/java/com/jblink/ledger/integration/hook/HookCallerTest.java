package com.jblink.ledger.integration.hook;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.absent;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.verification.LoggedRequest;
import com.jblink.ledger.integration.net.AddressPolicy;
import com.jblink.ledger.integration.net.OutboundUrlGuard;
import com.jblink.ledger.integration.webhook.WebhookSender;
import com.jblink.ledger.integration.webhook.WebhookSigner;
import com.jblink.ledger.service.HookTransport;
import com.jblink.ledger.service.config.WebhookProperties;
import java.net.InetAddress;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.web.client.RestClient;

/**
 * The hook HTTP call (08 §2; ticket 27). Ports Jblink {@code internal/hooks/client_test.go
 * TestExecuteHookSignature} ("signs with the configured secret", "sends no signature without a
 * secret"), plus the per-hook timeout and the {@code success} rule.
 */
class HookCallerTest {

  static final String BODY =
      "{\"transaction_id\":\"txn_1\",\"hook_type\":\"POST_TRANSACTION\",\"data\":{}}";
  static final Instant NOW = Instant.parse("2026-11-28T10:00:00Z");
  static final Map<String, String> HEADERS =
      Map.of("X-Hook-ID", "hook_1", "X-Hook-Type", "POST_TRANSACTION");

  WireMockServer server;
  HookCaller caller;

  @BeforeEach
  void start() {
    server = new WireMockServer(options().dynamicPort());
    server.start();
    caller =
        new HookCaller(
            new WebhookSender(
                RestClient.builder(),
                new WebhookProperties(
                    Duration.ofSeconds(5),
                    Duration.ofSeconds(30),
                    10,
                    Duration.ofSeconds(1),
                    Duration.ofHours(1)),
                Clock.fixed(NOW, ZoneOffset.UTC),
                OutboundUrlGuard.anyHost(
                    InetAddress::getAllByName,
                    a -> a.isLoopbackAddress() || AddressPolicy.PUBLIC_ONLY.allows(a))));
  }

  @AfterEach
  void stop() {
    server.stop();
  }

  @Test
  void signsWithTheConfiguredSecretAndNamesTheHook() {
    accept("{\"success\":true,\"message\":\"ok\"}");

    caller.call(url(), BODY, "whsec_t", HEADERS, Duration.ofSeconds(2));

    server.verify(
        postRequestedFor(urlEqualTo("/hook"))
            .withHeader("Content-Type", equalTo("application/json"))
            .withHeader("X-Hook-ID", equalTo("hook_1"))
            .withHeader("X-Hook-Type", equalTo("POST_TRANSACTION"))
            .withHeader(
                WebhookSigner.TIMESTAMP_HEADER, equalTo(Long.toString(NOW.getEpochSecond())))
            .withRequestBody(equalToJson(BODY)));
    LoggedRequest request = server.getAllServeEvents().getFirst().getRequest();
    assertThat(
            WebhookSigner.verify(
                "whsec_t",
                NOW.getEpochSecond(),
                request.getBodyAsString(),
                request.getHeader(WebhookSigner.SIGNATURE_HEADER)))
        .isTrue();
  }

  @Test
  void sendsNoSignatureWithoutASecret() {
    accept("{\"success\":true}");

    caller.call(url(), BODY, null, HEADERS, Duration.ofSeconds(2));

    server.verify(
        postRequestedFor(urlEqualTo("/hook"))
            .withHeader(WebhookSigner.SIGNATURE_HEADER, absent())
            .withHeader(WebhookSigner.TIMESTAMP_HEADER, absent())
            .withHeader("X-Hook-ID", equalTo("hook_1")));
  }

  // 08 §2: success means a 2xx answer whose JSON says "success": true.
  @ParameterizedTest(name = "{0} {1} -> {2}")
  @CsvSource(
      delimiter = '|',
      value = {
        "200|{\"success\":true}|true",
        "201|{\"success\":true,\"message\":\"m\",\"data\":{}}|true",
        "200|{\"success\":false,\"message\":\"no\"}|false",
        "200|{}|false",
        "200|not json|false",
        "200||false",
        "500|{\"success\":true}|false",
        "404|{\"success\":true}|false"
      })
  void aCallSucceedsOnlyOnA2xxWithSuccessTrue(int status, String body, boolean success) {
    server.stubFor(
        post("/hook")
            .willReturn(aResponse().withStatus(status).withBody(body == null ? "" : body)));

    HookTransport.Result result = caller.call(url(), BODY, "s", HEADERS, Duration.ofSeconds(2));

    assertThat(result.status()).isEqualTo(status);
    assertThat(result.success()).isEqualTo(success);
  }

  // Each hook has its own timeout: an answer slower than it is no answer.
  @Test
  void aSlowerAnswerThanTheHooksTimeoutThrows() {
    server.stubFor(
        post("/hook")
            .willReturn(
                aResponse().withStatus(200).withBody("{\"success\":true}").withFixedDelay(2500)));

    assertThatThrownBy(() -> caller.call(url(), BODY, "s", HEADERS, Duration.ofMillis(300)))
        .isInstanceOf(RuntimeException.class);
    // The same caller still honours a longer timeout for another hook.
    assertThat(caller.call(url(), BODY, "s", HEADERS, Duration.ofSeconds(5)).success()).isTrue();
  }

  // The transport never lets a call run past 60 s, and only uses whole seconds (bounded clients).
  @Test
  void theTimeoutIsClampedToWholeSecondsWithinOneToSixty() {
    assertThat(HookCaller.clamp(Duration.ofMinutes(10))).isEqualTo(Duration.ofSeconds(60));
    assertThat(HookCaller.clamp(Duration.ofMillis(300))).isEqualTo(Duration.ofSeconds(1));
    assertThat(HookCaller.clamp(Duration.ofMillis(2500))).isEqualTo(Duration.ofSeconds(3));
    assertThat(HookCaller.clamp(Duration.ZERO)).isEqualTo(Duration.ofSeconds(1));
  }

  // Item 10: hook URLs go through the same SSRF guard as webhooks.
  @Test
  void aHookUrlOnAPrivateAddressIsRefusedWithoutACall() {
    accept("{\"success\":true}");

    assertThatThrownBy(() ->
            caller.call(
                "http://10.0.0.1:" + server.port() + "/hook",
                BODY,
                "s",
                HEADERS,
                Duration.ofSeconds(1)))
        .isInstanceOf(RuntimeException.class);
    assertThat(server.getAllServeEvents()).isEmpty();
  }

  private void accept(String body) {
    server.stubFor(post("/hook").willReturn(aResponse().withStatus(200).withBody(body)));
  }

  private String url() {
    return "http://localhost:" + server.port() + "/hook";
  }
}
