package com.jblink.ledger.integration.webhook;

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
import com.jblink.ledger.service.config.WebhookProperties;
import com.jblink.ledger.service.model.WebhookTarget;
import java.net.ServerSocket;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;

/** Ports Blnk {@code webhooks_process_test.go} / {@code webhooks_test.go} for the HTTP sender. */
class WebhookSenderTest {

  static final String BODY =
      "{\"event\":\"transaction.applied\",\"data\":{\"transaction_id\":\"t\"}}";
  static final Instant NOW = Instant.parse("2026-11-28T10:00:00Z");

  WireMockServer server;
  WebhookSender sender;

  @BeforeEach
  void start() {
    server = new WireMockServer(options().dynamicPort());
    server.start();
    sender =
        new WebhookSender(
            RestClient.builder(),
            new WebhookProperties(
                Duration.ofSeconds(5),
                Duration.ofMillis(500),
                10,
                Duration.ofSeconds(1),
                Duration.ofHours(1)),
            Clock.fixed(NOW, ZoneOffset.UTC));
  }

  @AfterEach
  void stop() {
    server.stop();
  }

  // TestProcessWebhook_DeliversSignedPayload: body, timestamp, signature and custom headers.
  @Test
  void aDeliveryIsSignedAndCarriesTheTenantsHeaders() {
    server.stubFor(post("/hook").willReturn(aResponse().withStatus(204)));

    int status =
        sender.post(
            new WebhookTarget("tnt_a", url("/hook"), "whsec_a", Map.of("X-Tenant-Env", "a")), BODY);

    assertThat(status).isEqualTo(204);
    server.verify(
        postRequestedFor(urlEqualTo("/hook"))
            .withHeader("Content-Type", equalTo("application/json"))
            .withHeader("X-Tenant-Env", equalTo("a"))
            .withHeader(WebhookSigner.TIMESTAMP_HEADER, equalTo("1795860000"))
            .withRequestBody(equalToJson(BODY)));
    LoggedRequest request = server.getAllServeEvents().getFirst().getRequest();
    assertThat(request.getBodyAsString()).isEqualTo(BODY);
    assertThat(request.getHeader(WebhookSigner.SIGNATURE_HEADER))
        .isEqualTo(WebhookSigner.sign("whsec_a", 1_795_860_000L, BODY));
  }

  // A custom header cannot replace the signature.
  @Test
  void aCustomHeaderCannotOverrideTheSignature() {
    server.stubFor(post("/hook").willReturn(aResponse().withStatus(200)));

    sender.post(
        new WebhookTarget(
            "tnt_a", url("/hook"), "whsec_a", Map.of(WebhookSigner.SIGNATURE_HEADER, "forged")),
        BODY);

    assertThat(
            server
                .getAllServeEvents()
                .getFirst()
                .getRequest()
                .getHeader(WebhookSigner.SIGNATURE_HEADER))
        .isEqualTo(WebhookSigner.sign("whsec_a", 1_795_860_000L, BODY));
  }

  // TestProcessWebhook_NoSignatureHeadersWithEmptySecret
  @Test
  void withoutASecretTheDeliveryIsUnsigned() {
    server.stubFor(post("/hook").willReturn(aResponse().withStatus(200)));

    sender.post(new WebhookTarget("tnt_b", url("/hook"), null, Map.of()), BODY);

    server.verify(
        postRequestedFor(urlEqualTo("/hook"))
            .withHeader(WebhookSigner.SIGNATURE_HEADER, absent())
            .withHeader(WebhookSigner.TIMESTAMP_HEADER, absent()));
  }

  // TestProcessWebhook_Non2xxTriggersRetry: the status is reported, not swallowed.
  @Test
  void aNon2xxAnswerIsReturned() {
    server.stubFor(post("/hook").willReturn(aResponse().withStatus(503)));

    assertThat(sender.post(new WebhookTarget("t", url("/hook"), "s", Map.of()), BODY))
        .isEqualTo(503);
  }

  // TestProcessWebhook_ConnectionRefusedReturnsError
  @Test
  void aRefusedConnectionThrows() throws Exception {
    int closed;
    try (ServerSocket socket = new ServerSocket(0)) {
      closed = socket.getLocalPort();
    }
    WebhookTarget target =
        new WebhookTarget("t", "http://localhost:" + closed + "/x", "s", Map.of());

    assertThatThrownBy(() -> sender.post(target, BODY)).isInstanceOf(RuntimeException.class);
  }

  // The 30 s read timeout (shortened here) ends a hung delivery with an error.
  @Test
  void aSlowAnswerTimesOut() {
    server.stubFor(post("/slow").willReturn(aResponse().withStatus(200).withFixedDelay(2_000)));

    assertThatThrownBy(() -> sender.post(new WebhookTarget("t", url("/slow"), "s", Map.of()), BODY))
        .isInstanceOf(RuntimeException.class);
  }

  private String url(String path) {
    return "http://localhost:" + server.port() + path;
  }
}
