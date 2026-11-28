package com.jblink.ledger.integration.webhook;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.absent;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.client.WireMock;
import com.github.tomakehurst.wiremock.verification.LoggedRequest;
import com.jblink.ledger.integration.net.AddressPolicy;
import com.jblink.ledger.integration.net.OutboundUrlGuard;
import com.jblink.ledger.service.config.WebhookProperties;
import com.jblink.ledger.service.model.WebhookTarget;
import io.micrometer.common.KeyValue;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationHandler;
import io.micrometer.observation.ObservationRegistry;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.web.client.RestClient;

/** Ports Jblink {@code webhooks_process_test.go} / {@code webhooks_test.go} for the HTTP sender. */
@ExtendWith(OutputCaptureExtension.class)
class WebhookSenderTest {

  static final String BODY =
      "{\"event\":\"transaction.applied\",\"data\":{\"transaction_id\":\"t\"}}";
  static final Instant NOW = Instant.parse("2026-11-28T10:00:00Z");

  /**
   * Lets the tests reach WireMock on loopback; production uses {@link AddressPolicy#PUBLIC_ONLY}.
   */
  static final AddressPolicy LOOPBACK_OR_PUBLIC =
      a -> a.isLoopbackAddress() || AddressPolicy.PUBLIC_ONLY.allows(a);

  static final WebhookProperties PROPERTIES =
      new WebhookProperties(
          Duration.ofSeconds(5),
          Duration.ofMillis(500),
          10,
          Duration.ofSeconds(1),
          Duration.ofHours(1));

  WireMockServer server;
  WebhookSender sender;

  @BeforeEach
  void start() {
    server = new WireMockServer(options().dynamicPort());
    server.start();
    sender = sender(RestClient.builder(), LOOPBACK_OR_PUBLIC);
  }

  static WebhookSender sender(RestClient.Builder builder, AddressPolicy policy) {
    return new WebhookSender(
        builder,
        PROPERTIES,
        Clock.fixed(NOW, ZoneOffset.UTC),
        OutboundUrlGuard.anyHost(InetAddress::getAllByName, policy));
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

  // Item 7/10 (07 §10): a tenant URL that resolves to a private, loopback or metadata address is
  // refused before any connection is made.
  @Test
  void aUrlResolvingToAPrivateAddressIsRefusedWithoutARequest() {
    server.stubFor(post("/hook").willReturn(aResponse().withStatus(200)));
    WebhookSender guarded = sender(RestClient.builder(), AddressPolicy.PUBLIC_ONLY);

    assertThatThrownBy(
            () -> guarded.post(new WebhookTarget("t", url("/hook"), "s", Map.of()), BODY))
        .isInstanceOf(RuntimeException.class);
    assertThatThrownBy(() ->
            guarded.post(
                new WebhookTarget("t", "http://169.254.169.254/latest/meta-data", "s", Map.of()),
                BODY))
        .isInstanceOf(RuntimeException.class);
    assertThat(server.getAllServeEvents()).isEmpty();
  }

  // Only http and https are ever sent to.
  @Test
  void aNonHttpUrlIsRefused() {
    assertThatThrownBy(
            () -> sender.post(new WebhookTarget("t", "file:///etc/passwd", "s", Map.of()), BODY))
        .isInstanceOf(RuntimeException.class);
  }

  // A redirect is reported as the status it is and never followed (it could point inside).
  @Test
  void aRedirectIsNotFollowed() {
    server.stubFor(
        post("/hook")
            .willReturn(aResponse().withStatus(302).withHeader("Location", url("/inside"))));
    server.stubFor(post("/inside").willReturn(aResponse().withStatus(200)));

    assertThat(sender.post(new WebhookTarget("t", url("/hook"), "s", Map.of()), BODY))
        .isEqualTo(302);
    server.verify(0, postRequestedFor(urlEqualTo("/inside")));
  }

  // Item 8: the client observation records scheme and host only, never the path or query, which
  // may carry a token.
  @Test
  void theClientObservationRecordsOnlySchemeAndHost() {
    server.stubFor(post("/hook/secret-token").willReturn(aResponse().withStatus(200)));
    List<KeyValue> recorded = new CopyOnWriteArrayList<>();
    ObservationRegistry registry = ObservationRegistry.create();
    registry
        .observationConfig()
        .observationHandler(
            new ObservationHandler<Observation.Context>() {
              @Override
              public void onStop(Observation.Context context) {
                context.getAllKeyValues().forEach(recorded::add);
              }

              @Override
              public boolean supportsContext(Observation.Context context) {
                return true;
              }
            });
    WebhookSender observed =
        sender(RestClient.builder().observationRegistry(registry), LOOPBACK_OR_PUBLIC);

    observed.post(new WebhookTarget("t", url("/hook/secret-token?key=abc"), "s", Map.of()), BODY);

    assertThat(recorded).isNotEmpty();
    assertThat(recorded).noneMatch(kv -> kv.getValue().contains("secret-token"));
    assertThat(recorded).noneMatch(kv -> kv.getValue().contains("key=abc"));
    assertThat(recorded).contains(KeyValue.of("http.url", "http://localhost:" + server.port()));
  }

  // Item 8 follow-up: a failed send leaks the secret path or query into neither the exception it
  // throws (which the workers turn into the stored failure reason), the observation's error and
  // key values, nor the logs.
  @Test
  void aFailedSendKeepsTheUrlSecretOutOfTheErrorTheObservationAndTheLogs(CapturedOutput output)
      throws Exception {
    int closed;
    try (ServerSocket socket = new ServerSocket(0)) {
      closed = socket.getLocalPort();
    }
    server.stubFor(
        WireMock.post(urlPathEqualTo("/slow/secret-path"))
            .willReturn(aResponse().withStatus(200).withFixedDelay(2_000)));
    List<Observation.Context> stopped = new CopyOnWriteArrayList<>();
    ObservationRegistry registry = ObservationRegistry.create();
    registry
        .observationConfig()
        .observationHandler(
            new ObservationHandler<Observation.Context>() {
              @Override
              public void onStop(Observation.Context context) {
                stopped.add(context);
              }

              @Override
              public boolean supportsContext(Observation.Context context) {
                return true;
              }
            });
    WebhookSender observed =
        sender(RestClient.builder().observationRegistry(registry), LOOPBACK_OR_PUBLIC);
    WebhookSender guarded =
        sender(RestClient.builder().observationRegistry(registry), AddressPolicy.PUBLIC_ONLY);
    List<Runnable> failures =
        List.of(
            () ->
                observed.post(
                    new WebhookTarget(
                        "t",
                        "http://localhost:" + closed + "/secret-path?token=secret-query",
                        "s",
                        Map.of()),
                    BODY),
            () ->
                observed.post(
                    new WebhookTarget(
                        "t", url("/slow/secret-path?token=secret-query"), "s", Map.of()),
                    BODY),
            () ->
                guarded.post(
                    new WebhookTarget("t", url("/secret-path?token=secret-query"), "s", Map.of()),
                    BODY));

    for (Runnable failure : failures) {
      Throwable thrown = catchThrowable(failure::run);
      assertThat(thrown).isInstanceOf(RuntimeException.class);
      for (Throwable t = thrown; t != null; t = t.getCause()) {
        assertThat(String.valueOf(t.getMessage())).doesNotContain("secret");
      }
      assertThat(String.valueOf(thrown)).contains("localhost");
    }
    assertThat(stopped).hasSize(failures.size());
    assertThat(stopped).anyMatch(context -> context.getError() != null);
    for (Observation.Context context : stopped) {
      for (Throwable t = context.getError(); t != null; t = t.getCause()) {
        assertThat(String.valueOf(t.getMessage())).doesNotContain("secret");
      }
      assertThat(context.getAllKeyValues()).noneMatch(kv -> kv.getValue().contains("secret"));
    }
    assertThat(output.getAll()).doesNotContain("secret-path").doesNotContain("secret-query");
  }

  private String url(String path) {
    return "http://localhost:" + server.port() + path;
  }
}
