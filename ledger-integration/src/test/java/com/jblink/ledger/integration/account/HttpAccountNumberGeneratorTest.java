package com.jblink.ledger.integration.account;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.jblink.ledger.service.AccountNumberGenerator.Generated;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.web.client.RestClient;

/**
 * The account-number generator over HTTP (08 §8, 09 §1; Jblink {@code applyExternalAccount} and
 * {@code TestCreateAccountWithExternalGenerator}): success, error, timeout and the configured
 * headers, and no body in the logs.
 */
@ExtendWith(OutputCaptureExtension.class)
class HttpAccountNumberGeneratorTest {

  static final String SECRET_NUMBER = "8811223344";

  WireMockServer server;

  @BeforeEach
  void start() {
    server = new WireMockServer(options().dynamicPort());
    server.start();
  }

  @AfterEach
  void stop() {
    server.stop();
  }

  @Test
  void aGetWithTheConfiguredHeadersReturnsTheNumberAndBankName() {
    server.stubFor(
        get("/generateAccount")
            .willReturn(
                okJson(
                    "{\"account_number\": \""
                        + SECRET_NUMBER
                        + "\", \"bank_name\": \"Jblink Bank\"}")));

    Generated generated =
        generator(Duration.ofSeconds(2), Map.of("Authorization", "Bearer s3cr3t", "X-Env", "it"))
            .generate();

    assertThat(generated.accountNumber()).isEqualTo(SECRET_NUMBER);
    assertThat(generated.bankName()).isEqualTo("Jblink Bank");
    assertThat(generated.toString()).doesNotContain(SECRET_NUMBER);
    server.verify(
        getRequestedFor(urlEqualTo("/generateAccount"))
            .withHeader("Authorization", equalTo("Bearer s3cr3t"))
            .withHeader("X-Env", equalTo("it")));
  }

  @Test
  void aNon2xxAnswerFailsWithoutEchoingTheBody(CapturedOutput output) {
    server.stubFor(
        get("/generateAccount")
            .willReturn(
                aResponse()
                    .withStatus(503)
                    .withBody("{\"account_number\":\"" + SECRET_NUMBER + "\"}")));

    assertThatThrownBy(() -> generator(Duration.ofSeconds(2), Map.of()).generate())
        .hasMessageContaining("503")
        .hasMessageNotContaining(SECRET_NUMBER);
    assertThat(output.getAll()).doesNotContain(SECRET_NUMBER);
  }

  @Test
  void aSlowGeneratorTimesOut() {
    server.stubFor(
        get("/generateAccount")
            .willReturn(
                okJson("{\"account_number\": \"1\", \"bank_name\": \"b\"}").withFixedDelay(3_000)));

    long start = System.nanoTime();
    assertThatThrownBy(() -> generator(Duration.ofMillis(300), Map.of()).generate())
        .isInstanceOf(RuntimeException.class);
    assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(2));
  }

  @Test
  void anAnswerWithoutANumberOrBankNameFails(CapturedOutput output) {
    server.stubFor(
        get("/generateAccount")
            .willReturn(okJson("{\"account_number\": \"" + SECRET_NUMBER + "\"}")));
    assertThatThrownBy(() -> generator(Duration.ofSeconds(2), Map.of()).generate())
        .hasMessageNotContaining(SECRET_NUMBER);

    server.stubFor(get("/generateAccount").willReturn(okJson("not json " + SECRET_NUMBER)));
    assertThatThrownBy(() -> generator(Duration.ofSeconds(2), Map.of()).generate())
        .hasMessageNotContaining(SECRET_NUMBER);
    assertThat(output.getAll()).doesNotContain(SECRET_NUMBER);
  }

  @Test
  void anUnreachableGeneratorFails() {
    int port = server.port();
    server.stop();
    HttpAccountNumberGenerator unreachable =
        new HttpAccountNumberGenerator(
            RestClient.builder(),
            properties(
                "http://localhost:" + port + "/generateAccount", Duration.ofSeconds(1), Map.of()));
    assertThatThrownBy(unreachable::generate).isInstanceOf(RuntimeException.class);
  }

  @Test
  void enabledFollowsTheProperty() {
    assertThat(generator(Duration.ofSeconds(1), Map.of()).enabled()).isTrue();
    assertThat(
            new HttpAccountNumberGenerator(
                    RestClient.builder(),
                    new AccountNumberGenerationProperties(
                        false,
                        new AccountNumberGenerationProperties.HttpService(
                            null, Duration.ofSeconds(1), Map.of())))
                .enabled())
        .isFalse();
  }

  @Test
  void anEnabledGeneratorNeedsAnAbsoluteHttpUrl() {
    for (String bad : new String[] {"", "ftp://x/y", "/relative", "http://"}) {
      assertThatThrownBy(() -> properties(bad, Duration.ofSeconds(1), Map.of()))
          .isInstanceOf(IllegalArgumentException.class);
    }
    assertThatThrownBy(() ->
            new AccountNumberGenerationProperties(
                true,
                new AccountNumberGenerationProperties.HttpService(
                    "http://x/y", Duration.ZERO, Map.of())))
        .isInstanceOf(IllegalArgumentException.class);
  }

  private HttpAccountNumberGenerator generator(Duration timeout, Map<String, String> headers) {
    return new HttpAccountNumberGenerator(
        RestClient.builder(), properties(server.url("/generateAccount"), timeout, headers));
  }

  private static AccountNumberGenerationProperties properties(
      String url, Duration timeout, Map<String, String> headers) {
    return new AccountNumberGenerationProperties(
        true, new AccountNumberGenerationProperties.HttpService(url, timeout, headers));
  }
}
