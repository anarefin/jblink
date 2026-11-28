package com.jblink.ledger.web.advice;

import static org.assertj.core.api.Assertions.assertThat;

import com.jblink.ledger.common.exception.PayloadTooLargeException;
import com.jblink.ledger.security.config.SecurityConfiguration;
import com.jblink.ledger.web.config.WebHttpConfiguration;
import jakarta.servlet.RequestDispatcher;
import jakarta.servlet.ServletException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

/**
 * Failures outside Spring MVC (an exception thrown by a servlet filter, a container-level status)
 * reach {@code /error}; they get the same envelope (06 §1) instead of Boot's default body.
 */
@WebMvcTest(LedgerErrorController.class)
@Import({SecurityConfiguration.class, WebHttpConfiguration.class})
class LedgerErrorControllerTest {

  /** The security filter chain authenticates master keys through it. */
  @MockitoBean com.jblink.ledger.service.TenantService tenantService;

  @MockitoBean com.jblink.ledger.service.ApiKeyService apiKeyService;

  @Autowired MockMvcTester mvc;

  @ParameterizedTest
  @CsvSource({
    "400, GEN_BAD_REQUEST",
    "401, AUTH_MISSING_API_KEY",
    "403, AUTH_INSUFFICIENT_PERMISSIONS",
    "404, GEN_NOT_FOUND",
    "405, GEN_NOT_FOUND",
    "413, GEN_PAYLOAD_TOO_LARGE",
    "429, GEN_RATE_LIMITED",
    "415, GEN_BAD_REQUEST",
    "500, GEN_INTERNAL",
    "503, GEN_INTERNAL",
  })
  void containerStatusesMapOntoTheCatalogue(int status, String code) {
    assertThat(mvc.get().uri("/error").requestAttr(RequestDispatcher.ERROR_STATUS_CODE, status))
        .bodyJson()
        .isLenientlyEqualTo("{\"error_detail\":{\"code\":\"%s\"}}".formatted(code));
  }

  @Test
  void aLedgerExceptionThrownByAFilterKeepsItsCode() {
    assertThat(
            mvc.get()
                .uri("/error")
                .requestAttr(RequestDispatcher.ERROR_STATUS_CODE, 500)
                .requestAttr(
                    RequestDispatcher.ERROR_EXCEPTION,
                    new ServletException(new PayloadTooLargeException("too large"))))
        .hasStatus(413)
        .bodyJson()
        .isLenientlyEqualTo(
            "{\"error\":\"too large\",\"error_detail\":{\"code\":\"GEN_PAYLOAD_TOO_LARGE\"}}");
  }

  @Test
  void anUnexpectedFilterFailureIsSanitised() {
    assertThat(
            mvc.get()
                .uri("/error")
                .requestAttr(RequestDispatcher.ERROR_STATUS_CODE, 500)
                .requestAttr(
                    RequestDispatcher.ERROR_EXCEPTION, new IllegalStateException("secret")))
        .hasStatus(500)
        .bodyJson()
        .isStrictlyEqualTo(
            "{\"error\":\"internal server error\",\"error_detail\":{\"code\":\"GEN_INTERNAL\","
                + "\"message\":\"internal server error\",\"details\":null}}");
  }
}
