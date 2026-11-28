package com.jblink.ledger.security.filter;

import static org.assertj.core.api.Assertions.assertThat;

import com.jblink.ledger.security.config.ErrorEnvelopeWriter;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import tools.jackson.databind.json.JsonMapper;

/**
 * Port of Jblink {@code api/middleware/metrics_security_test.go} (07 §7, API-7): the bearer token
 * matrix of the metrics endpoint. Same scenario names as the Go table.
 */
class MetricsBearerTokenFilterTest {

  static final String TOKEN = "s3cr3t-metrics-token";

  static Stream<Arguments> tokenMatrix() {
    return Stream.of(
        // secure mode ON, token missing: hard lockdown (misconfiguration)
        row(
            "secure on, no token configured, no header -> 403",
            true,
            null,
            null,
            403,
            "AUTH_METRICS_DISABLED"),
        row(
            "secure on, no token configured, attacker supplies a bearer token anyway -> still 403",
            true,
            null,
            "Bearer anything",
            403,
            "AUTH_METRICS_DISABLED"),
        // open access: secure OFF and no token
        row("secure off, no token, no header -> open access", false, null, null, 200, null),
        row(
            "secure off, no token, garbage header is ignored -> open access",
            false,
            null,
            "Bearer junk",
            200,
            null),
        // token configured (secure ON): adversarial header matrix
        row(
            "missing Authorization header -> 401",
            true,
            TOKEN,
            null,
            401,
            "AUTH_METRICS_TOKEN_REQUIRED"),
        row(
            "empty Authorization header value -> 401",
            true,
            TOKEN,
            "",
            401,
            "AUTH_METRICS_TOKEN_REQUIRED"),
        row(
            "bare 'Bearer' with no token -> 401",
            true,
            TOKEN,
            "Bearer",
            401,
            "AUTH_METRICS_TOKEN_REQUIRED"),
        row(
            "'Bearer ' with empty token -> 401 invalid token",
            true,
            TOKEN,
            "Bearer ",
            401,
            "AUTH_INVALID_BEARER_TOKEN"),
        row(
            "lowercase 'bearer' scheme -> 401",
            true,
            TOKEN,
            "bearer " + TOKEN,
            401,
            "AUTH_METRICS_TOKEN_REQUIRED"),
        row(
            "uppercase 'BEARER' scheme -> 401",
            true,
            TOKEN,
            "BEARER " + TOKEN,
            401,
            "AUTH_METRICS_TOKEN_REQUIRED"),
        row(
            "Basic scheme with the right token inside -> 401",
            true,
            TOKEN,
            "Basic " + TOKEN,
            401,
            "AUTH_METRICS_TOKEN_REQUIRED"),
        row(
            "double space between scheme and token -> 401",
            true,
            TOKEN,
            "Bearer  " + TOKEN,
            401,
            "AUTH_INVALID_BEARER_TOKEN"),
        row(
            "trailing whitespace after token -> 401",
            true,
            TOKEN,
            "Bearer " + TOKEN + " ",
            401,
            "AUTH_INVALID_BEARER_TOKEN"),
        row(
            "wrong token -> 401",
            true,
            TOKEN,
            "Bearer totally-wrong",
            401,
            "AUTH_INVALID_BEARER_TOKEN"),
        row(
            "prefix of the real token -> 401",
            true,
            TOKEN,
            "Bearer s3cr3t",
            401,
            "AUTH_INVALID_BEARER_TOKEN"),
        row(
            "real token plus suffix -> 401",
            true,
            TOKEN,
            "Bearer " + TOKEN + "x",
            401,
            "AUTH_INVALID_BEARER_TOKEN"),
        row("correct bearer token -> 200", true, TOKEN, "Bearer " + TOKEN, 200, null),
        // token configured but secure OFF: token must still be enforced
        row(
            "secure off but token configured, no header -> 401",
            false,
            TOKEN,
            null,
            401,
            "AUTH_METRICS_TOKEN_REQUIRED"),
        row(
            "secure off but token configured, correct token -> 200",
            false,
            TOKEN,
            "Bearer " + TOKEN,
            200,
            null));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("tokenMatrix")
  void tokenMatrix(
      String name,
      boolean secure,
      @Nullable String token,
      @Nullable String header,
      int expectedStatus,
      @Nullable String expectedCode)
      throws Exception {
    MockHttpServletRequest request = new MockHttpServletRequest("GET", "/metrics");
    if (header != null) {
      request.addHeader("Authorization", header);
    }
    MockHttpServletResponse response = new MockHttpServletResponse();
    AtomicBoolean reached = new AtomicBoolean();

    filter(secure, token).doFilter(request, response, (req, res) -> reached.set(true));

    assertThat(reached.get()).as("protected handler invoked").isEqualTo(expectedStatus == 200);
    if (expectedCode == null) {
      assertThat(response.getStatus()).isEqualTo(200);
    } else {
      assertThat(response.getStatus()).isEqualTo(expectedStatus);
      assertThat(response.getContentType()).startsWith("application/json");
      assertThat(response.getContentAsString()).contains("\"code\":\"" + expectedCode + "\"");
      if (token != null) {
        assertThat(response.getContentAsString()).doesNotContain(token);
      }
    }
  }

  @Test
  void tokenInQueryStringIsNotAccepted() throws Exception {
    MockHttpServletRequest request = new MockHttpServletRequest("GET", "/metrics");
    request.setQueryString("access_token=qtoken&token=qtoken");
    request.addParameter("access_token", "qtoken");
    request.addParameter("token", "qtoken");
    MockHttpServletResponse response = new MockHttpServletResponse();
    AtomicBoolean reached = new AtomicBoolean();

    filter(true, "qtoken").doFilter(request, response, (req, res) -> reached.set(true));

    assertThat(response.getStatus()).isEqualTo(401);
    assertThat(reached).isFalse();
  }

  @Test
  void lockdownResponseIsTheJblinkJsonEnvelope() throws Exception {
    MockHttpServletResponse response = new MockHttpServletResponse();

    filter(true, null)
        .doFilter(
            new MockHttpServletRequest("GET", "/metrics"),
            response,
            (req, res) -> {
              throw new AssertionError("next handler must not be reached in lockdown mode");
            });

    String message =
        "Metrics endpoint unavailable: metrics_bearer_token must be configured when secure mode"
            + " is enabled";
    assertThat(response.getStatus()).isEqualTo(403);
    assertThat(JsonMapper.builder().build().readTree(response.getContentAsString()))
        .isEqualTo(
            JsonMapper.builder()
                .build()
                .readTree(
                    """
                    {"error": "%s",
                     "error_detail": {"code": "AUTH_METRICS_DISABLED", "message": "%s",
                                      "details": null}}
                    """
                        .formatted(message, message)));
  }

  private static MetricsBearerTokenFilter filter(boolean secure, @Nullable String token) {
    return new MetricsBearerTokenFilter(
        new ErrorEnvelopeWriter(JsonMapper.builder().build()), secure, token);
  }

  private static Arguments row(
      String name,
      boolean secure,
      @Nullable String token,
      @Nullable String header,
      int status,
      @Nullable String code) {
    return Arguments.of(name, secure, token, header, status, code);
  }
}
