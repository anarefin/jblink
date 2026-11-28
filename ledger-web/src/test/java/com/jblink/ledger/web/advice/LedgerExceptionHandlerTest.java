package com.jblink.ledger.web.advice;

import static com.jblink.ledger.web.TestCallers.user;
import static org.assertj.core.api.Assertions.assertThat;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.security.config.SecurityConfiguration;
import com.jblink.ledger.web.config.WebHttpConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

/**
 * 06 §1-§2 envelope for every mapped exception type. Ports Jblink {@code api/errors_test.go} and
 * the routing cases of {@code api/error_detail_api_test.go} that need no domain endpoints yet.
 */
@WebMvcTest(ErrorProbeController.class)
@Import({SecurityConfiguration.class, WebHttpConfiguration.class})
@ExtendWith(OutputCaptureExtension.class)
class LedgerExceptionHandlerTest {

  /** The security filter chain authenticates master keys through it. */
  @MockitoBean com.jblink.ledger.service.TenantService tenantService;

  @MockitoBean com.jblink.ledger.service.ApiKeyService apiKeyService;

  @Autowired MockMvcTester mvc;

  @ParameterizedTest
  @EnumSource(
      value = ErrorCode.class,
      names = {"GEN_INTERNAL"},
      mode = EnumSource.Mode.EXCLUDE)
  void everyCatalogueCodeIsAnsweredWithItsStatusAndTheStandardEnvelope(ErrorCode code) {
    assertThat(mvc.get().uri("/probe/codes/{code}", code.name()).with(user("u")))
        .hasStatus(code.status())
        .bodyJson()
        .isStrictlyEqualTo(
            "{\"error\":\"probe %1$s\",\"error_detail\":{\"code\":\"%1$s\",\"message\":\"probe %1$s\",\"details\":null}}"
                .formatted(code.name()));
  }

  @Test
  void respondErrorKeepsDetails() {
    assertThat(mvc.get().uri("/probe/details").with(user("u")))
        .hasStatus(400)
        .bodyJson()
        .isStrictlyEqualTo(
            "{\"error\":\"invalid distribution\",\"error_detail\":{\"code\":\"TXN_INVALID_DISTRIBUTION\","
                + "\"message\":\"invalid distribution\",\"details\":{\"index\":2}}}");
  }

  @Test
  void idempotencyMismatchNamesTheStoredTransaction() {
    assertThat(mvc.get().uri("/probe/idempotency").with(user("u")))
        .hasStatus(409)
        .bodyJson()
        .isLenientlyEqualTo(
            "{\"error_detail\":{\"code\":\"TXN_IDEMPOTENCY_MISMATCH\","
                + "\"details\":{\"transaction_id\":\"txn_1\",\"reference\":\"ref_1\"}}}");
  }

  @Test
  void resourceLockedAnswers423WithRetryAfter() {
    assertThat(mvc.get().uri("/probe/locked").with(user("u")))
        .hasStatus(423)
        .hasHeader("Retry-After", "1")
        .bodyJson()
        .isLenientlyEqualTo(
            "{\"error\":\"failed to acquire lock on balance bln_1\","
                + "\"error_detail\":{\"code\":\"GEN_RESOURCE_LOCKED\"}}");
  }

  @Test
  void optimisticLockFailureIsAConflict() {
    assertThat(mvc.get().uri("/probe/optimistic").with(user("u")))
        .hasStatus(409)
        .bodyJson()
        .isLenientlyEqualTo("{\"error_detail\":{\"code\":\"GEN_CONFLICT\"}}");
  }

  @Test
  void unexpectedExceptionIsSanitisedAndLoggedWithTheRequestId(CapturedOutput output) {
    assertThat(mvc.get().uri("/probe/boom").header("X-Request-Id", "req-boom-1").with(user("u")))
        .hasStatus(500)
        .bodyJson()
        .isStrictlyEqualTo(
            "{\"error\":\"internal server error\",\"error_detail\":{\"code\":\"GEN_INTERNAL\","
                + "\"message\":\"internal server error\",\"details\":null}}");
    assertThat(output.getAll())
        .contains("req-boom-1")
        .contains("FATAL: password authentication failed for ledger_app");
  }

  @Test
  void genInternalNeverEchoesTheExceptionMessage() {
    assertThat(mvc.get().uri("/probe/codes/GEN_INTERNAL").with(user("u")))
        .hasStatus(500)
        .bodyJson()
        .isLenientlyEqualTo(
            "{\"error\":\"internal server error\",\"error_detail\":{\"code\":\"GEN_INTERNAL\","
                + "\"message\":\"internal server error\"}}");
  }

  @Test
  void otherServerCodesKeepTheirMessage() {
    // Jblink TestRespondErrorDefault...: explicit 5xx codes keep the original message.
    assertThat(mvc.get().uri("/probe/codes/RECON_START_FAILED").with(user("u")))
        .hasStatus(500)
        .bodyJson()
        .isLenientlyEqualTo("{\"error\":\"probe RECON_START_FAILED\"}");
  }

  @Test
  void malformedBodyIsGenMalformedRequest() {
    assertThat(
            mvc.post()
                .uri("/probe/transactions")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{bad json")
                .with(user("u")))
        .hasStatus(400)
        .bodyJson()
        .isLenientlyEqualTo("{\"error_detail\":{\"code\":\"GEN_MALFORMED_REQUEST\"}}");
  }

  @Test
  void noRouteIsGenNotFound() {
    assertThat(mvc.get().uri("/no/such/route").with(user("u")))
        .hasStatus(404)
        .bodyJson()
        .isLenientlyEqualTo("{\"error_detail\":{\"code\":\"GEN_NOT_FOUND\"}}");
  }

  @Test
  void transactionValidationUsesTheLegacyErrorsKey() {
    assertThat(
            mvc.post()
                .uri("/probe/transactions")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"preciseAmount\": -5}")
                .with(user("u")))
        .hasStatus(400)
        .bodyJson()
        .isStrictlyEqualTo(
            "{\"errors\":{\"currency\":\"must not be blank\",\"precise_amount\":\"must be greater than 0\"},"
                + "\"error_detail\":{\"code\":\"TXN_VALIDATION_ERROR\","
                + "\"message\":\"currency: must not be blank; precise_amount: must be greater than 0.\","
                + "\"details\":{\"currency\":\"must not be blank\",\"precise_amount\":\"must be greater than 0\"}}}");
  }

  @Test
  void entityValidationWithoutTheLegacyKeyUsesError() {
    assertThat(
            mvc.post()
                .uri("/probe/identities")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}")
                .with(user("u")))
        .hasStatus(400)
        .bodyJson()
        .isLenientlyEqualTo(
            "{\"error\":\"first_name: must not be blank.\","
                + "\"error_detail\":{\"code\":\"IDT_VALIDATION_ERROR\"}}");
  }

  @Test
  void otherValidationFailuresAreGenValidationError() {
    assertThat(
            mvc.post()
                .uri("/probe/plain")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}")
                .with(user("u")))
        .hasStatus(400)
        .bodyJson()
        .isLenientlyEqualTo(
            "{\"error\":\"name: must not be blank.\","
                + "\"error_detail\":{\"code\":\"GEN_VALIDATION_ERROR\"}}");
  }

  @Test
  void parameterConstraintViolationIsGenValidationError() {
    assertThat(mvc.get().uri("/probe/limit?limit=0").with(user("u")))
        .hasStatus(400)
        .bodyJson()
        .isLenientlyEqualTo("{\"error_detail\":{\"code\":\"GEN_VALIDATION_ERROR\"}}");
  }

  @Test
  void missingParameterIsGenMissingParameter() {
    assertThat(mvc.get().uri("/probe/param").with(user("u")))
        .hasStatus(400)
        .bodyJson()
        .isLenientlyEqualTo("{\"error_detail\":{\"code\":\"GEN_MISSING_PARAMETER\"}}");
  }

  @Test
  void oversizedUploadIsGenPayloadTooLarge() {
    assertThat(mvc.get().uri("/probe/upload").with(user("u")))
        .hasStatus(413)
        .bodyJson()
        .isLenientlyEqualTo("{\"error_detail\":{\"code\":\"GEN_PAYLOAD_TOO_LARGE\"}}");
  }

  @Test
  void unauthenticatedRequestsGetTheEnvelopeToo() {
    assertThat(mvc.get().uri("/probe/locked"))
        .hasStatus(401)
        .bodyJson()
        .isStrictlyEqualTo(
            "{\"error\":\"authentication required\",\"error_detail\":"
                + "{\"code\":\"AUTH_MISSING_API_KEY\",\"message\":\"authentication required\","
                + "\"details\":null}}");
  }
}
