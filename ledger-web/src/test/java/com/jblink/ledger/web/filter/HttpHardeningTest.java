package com.jblink.ledger.web.filter;

import static com.jblink.ledger.web.TestCallers.user;
import static org.assertj.core.api.Assertions.assertThat;

import com.jblink.ledger.security.config.SecurityConfiguration;
import com.jblink.ledger.web.config.WebHttpConfiguration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/**
 * API-8, API-9 and 07 §6 through the real filter chain. Ports Jblink {@code
 * api/middleware/request_size_test.go} with the same 1 KiB limit.
 */
@WebMvcTest(
    controllers = com.jblink.ledger.web.advice.ErrorProbeController.class,
    properties = "ledger.http.max-request-body-size=1KB")
@Import({SecurityConfiguration.class, WebHttpConfiguration.class})
class HttpHardeningTest {

  /** The security filter chain authenticates master keys through it. */
  @MockitoBean com.jblink.ledger.service.TenantService tenantService;

  @MockitoBean com.jblink.ledger.service.ApiKeyService apiKeyService;

  private static final int LIMIT = 1024;

  @Autowired MockMvcTester mvc;

  @Test
  void securityHeadersAreOnSuccessfulResponses() {
    assertSecurityHeaders(mvc.get().uri("/probe/ok").with(user("u")).exchange());
  }

  @Test
  void securityHeadersAreOnErrorResponses() {
    assertSecurityHeaders(mvc.get().uri("/probe/boom").with(user("u")).exchange());
    assertSecurityHeaders(mvc.get().uri("/probe/ok").exchange()); // 401 from Spring Security
  }

  @Test
  void hstsIsOmittedOnPlainHttp() {
    assertThat(mvc.get().uri("/probe/ok").with(user("u")))
        .doesNotContainHeader("Strict-Transport-Security");
  }

  @Test
  void hstsIsSetWhenTheRequestIsHttps() {
    assertThat(mvc.get().uri("/probe/ok").secure(true).with(user("u")))
        .hasHeader("Strict-Transport-Security", "max-age=31536000; includeSubDomains");
  }

  @Test
  void hstsIsSetBehindATlsTerminatingProxy() {
    assertThat(mvc.get().uri("/probe/ok").header("X-Forwarded-Proto", "HTTPS").with(user("u")))
        .hasHeader("Strict-Transport-Security", "max-age=31536000; includeSubDomains");
  }

  @Test
  void corsStaysDisabled() {
    assertThat(
            mvc.options()
                .uri("/probe/ok")
                .header("Origin", "https://evil.example")
                .header("Access-Control-Request-Method", "GET"))
        .doesNotContainHeader("Access-Control-Allow-Origin");
  }

  @Test
  void anIncomingRequestIdIsEchoed() {
    assertThat(mvc.get().uri("/probe/ok").header("X-Request-Id", "req-123").with(user("u")))
        .hasHeader("X-Request-Id", "req-123");
  }

  @Test
  void aRequestIdIsGeneratedWhenAbsent() {
    MvcTestResult first = mvc.get().uri("/probe/ok").with(user("u")).exchange();
    MvcTestResult second = mvc.get().uri("/probe/ok").with(user("u")).exchange();

    String id = first.getResponse().getHeader("X-Request-Id");
    assertThat(id).matches("[0-9a-f-]{36}");
    assertThat(second.getResponse().getHeader("X-Request-Id")).isNotEqualTo(id);
  }

  @Test
  void anUnsafeIncomingRequestIdIsReplaced() {
    String id =
        mvc.get()
            .uri("/probe/ok")
            .header("X-Request-Id", "evil\nINFO forged log line")
            .with(user("u"))
            .exchange()
            .getResponse()
            .getHeader("X-Request-Id");

    assertThat(id).matches("[0-9a-f-]{36}");
  }

  @Test
  void theRequestIdIsOnErrorResponses() {
    assertThat(mvc.get().uri("/probe/ok").header("X-Request-Id", "req-401"))
        .hasStatus(401)
        .hasHeader("X-Request-Id", "req-401");
  }

  @Test
  void bodyWithinTheLimitIsReadNormally() {
    assertThat(mvc.post().uri("/probe/echo").content("a".repeat(512)).with(user("u")))
        .hasStatusOk()
        .hasBodyTextEqualTo("read 512 bytes");
  }

  @Test
  void bodyOverTheLimitIsRejectedBeforeTheController() {
    assertThat(
            mvc.post()
                .uri("/probe/echo")
                .content("a".repeat(LIMIT * 4))
                .header("X-Request-Id", "req-413")
                .with(user("u")))
        .hasStatus(413)
        .hasHeader("X-Request-Id", "req-413")
        .hasHeader("X-Content-Type-Options", "nosniff")
        .bodyJson()
        .isStrictlyEqualTo(
            "{\"error\":\"request body exceeds the maximum allowed size\",\"error_detail\":"
                + "{\"code\":\"GEN_PAYLOAD_TOO_LARGE\","
                + "\"message\":\"request body exceeds the maximum allowed size\",\"details\":null}}");
  }

  @Test
  void bodyOverTheLimitIsRejectedEvenWithoutCredentials() {
    assertThat(mvc.post().uri("/probe/echo").content("a".repeat(LIMIT * 4))).hasStatus(413);
  }

  @Test
  void multipartUploadsAreNotCappedByThisFilter() {
    assertThat(
            mvc.post()
                .uri("/probe/echo")
                .contentType("multipart/form-data; boundary=x")
                .content("a".repeat(LIMIT * 4))
                .with(user("u")))
        .hasStatusOk();
  }

  @Test
  void anOversizedJsonBodyIsGenPayloadTooLarge() {
    assertThat(
            mvc.post()
                .uri("/probe/plain")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"" + "a".repeat(LIMIT * 2) + "\"}")
                .with(user("u")))
        .hasStatus(413)
        .bodyJson()
        .isLenientlyEqualTo("{\"error_detail\":{\"code\":\"GEN_PAYLOAD_TOO_LARGE\"}}");
  }

  private static void assertSecurityHeaders(MvcTestResult result) {
    assertThat(result)
        .hasHeader("X-Content-Type-Options", "nosniff")
        .hasHeader("X-Frame-Options", "DENY")
        .hasHeader("Content-Security-Policy", "default-src 'none'")
        .hasHeader("Cache-Control", "no-store");
  }
}
