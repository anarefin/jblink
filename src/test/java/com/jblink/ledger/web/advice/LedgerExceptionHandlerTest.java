package com.jblink.ledger.web.advice;

import static com.jblink.ledger.web.TestCallers.admin;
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
import org.springframework.test.web.servlet.assertj.MockMvcTester;

/**
 * 06 §1-§2 envelope for every mapped exception type. Ports Jblink {@code api/errors_test.go} and
 * the routing cases of {@code api/error_detail_api_test.go} that need no domain endpoints yet.
 */
@WebMvcTest(ErrorProbeController.class)
@Import({ErrorProbeController.class, SecurityConfiguration.class, WebHttpConfiguration.class})
@ExtendWith(OutputCaptureExtension.class)
class LedgerExceptionHandlerTest {

  @Autowired MockMvcTester mvc;

  @ParameterizedTest
  @EnumSource(
      value = ErrorCode.class,
      names = {"GEN_INTERNAL"},
      mode = EnumSource.Mode.EXCLUDE)
  void everyCatalogueCodeIsAnsweredWithItsStatusAndTheStandardEnvelope(ErrorCode code) {
    assertThat(mvc.get().uri("/events/probe/codes/{code}", code.name()).with(admin()))
        .hasStatus(code.status())
        .bodyJson()
        .isStrictlyEqualTo(
            "{\"error\":\"probe %1$s\",\"error_detail\":{\"code\":\"%1$s\",\"message\":\"probe %1$s\",\"details\":null}}"
                .formatted(code.name()));
  }

  @Test
  void respondErrorKeepsDetails() {
    assertThat(mvc.get().uri("/events/probe/details").with(admin()))
        .hasStatus(400)
        .bodyJson()
        .isStrictlyEqualTo(
            "{\"error\":\"invalid distribution\",\"error_detail\":{\"code\":\"TXN_INVALID_DISTRIBUTION\","
                + "\"message\":\"invalid distribution\",\"details\":{\"index\":2}}}");
  }

  @Test
  void idempotencyMismatchNamesTheStoredTransaction() {
    assertThat(mvc.get().uri("/events/probe/idempotency").with(admin()))
        .hasStatus(409)
        .bodyJson()
        .isLenientlyEqualTo(
            "{\"error_detail\":{\"code\":\"TXN_IDEMPOTENCY_MISMATCH\","
                + "\"details\":{\"transaction_id\":\"txn_1\",\"reference\":\"ref_1\"}}}");
  }

  @Test
  void resourceLockedAnswers423WithRetryAfter() {
    assertThat(mvc.get().uri("/events/probe/locked").with(admin()))
        .hasStatus(423)
        .hasHeader("Retry-After", "1")
        .bodyJson()
        .isLenientlyEqualTo(
            "{\"error\":\"failed to acquire lock on balance bln_1\","
                + "\"error_detail\":{\"code\":\"GEN_RESOURCE_LOCKED\"}}");
  }

  @Test
  void optimisticLockFailureIsAConflict() {
    assertThat(mvc.get().uri("/events/probe/optimistic").with(admin()))
        .hasStatus(409)
        .bodyJson()
        .isLenientlyEqualTo("{\"error_detail\":{\"code\":\"GEN_CONFLICT\"}}");
  }

  @Test
  void unexpectedExceptionIsSanitisedAndLoggedWithTheRequestId(CapturedOutput output) {
    assertThat(
            mvc.get().uri("/events/probe/boom").header("X-Request-Id", "req-boom-1").with(admin()))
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
    assertThat(mvc.get().uri("/events/probe/codes/GEN_INTERNAL").with(admin()))
        .hasStatus(500)
        .bodyJson()
        .isLenientlyEqualTo(
            "{\"error\":\"internal server error\",\"error_detail\":{\"code\":\"GEN_INTERNAL\","
                + "\"message\":\"internal server error\"}}");
  }

  @Test
  void otherServerCodesKeepTheirMessage() {
    // Jblink TestRespondErrorDefault...: explicit 5xx codes keep the original message.
    assertThat(mvc.get().uri("/events/probe/codes/RECON_START_FAILED").with(admin()))
        .hasStatus(500)
        .bodyJson()
        .isLenientlyEqualTo("{\"error\":\"probe RECON_START_FAILED\"}");
  }

  @Test
  void malformedBodyIsGenMalformedRequest() {
    assertThat(
            mvc.post()
                .uri("/events/probe/transactions")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{bad json")
                .with(admin()))
        .hasStatus(400)
        .bodyJson()
        .isLenientlyEqualTo("{\"error_detail\":{\"code\":\"GEN_MALFORMED_REQUEST\"}}");
  }

  @Test
  void noRouteIsGenNotFound() {
    assertThat(mvc.get().uri("/events/no/such/route").with(admin()))
        .hasStatus(404)
        .bodyJson()
        .isLenientlyEqualTo("{\"error_detail\":{\"code\":\"GEN_NOT_FOUND\"}}");
  }

  @Test
  void transactionValidationUsesTheLegacyErrorsKey() {
    assertThat(
            mvc.post()
                .uri("/events/probe/transactions")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"preciseAmount\": -5}")
                .with(admin()))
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
                .uri("/events/probe/entities")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}")
                .with(admin()))
        .hasStatus(400)
        .bodyJson()
        .isLenientlyEqualTo(
            "{\"error\":\"label: must not be blank.\","
                + "\"error_detail\":{\"code\":\"BAL_VALIDATION_ERROR\"}}");
  }

  @Test
  void otherValidationFailuresAreGenValidationError() {
    assertThat(
            mvc.post()
                .uri("/events/probe/plain")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}")
                .with(admin()))
        .hasStatus(400)
        .bodyJson()
        .isLenientlyEqualTo(
            "{\"error\":\"name: must not be blank.\","
                + "\"error_detail\":{\"code\":\"GEN_VALIDATION_ERROR\"}}");
  }

  @Test
  void parameterConstraintViolationIsGenValidationError() {
    assertThat(mvc.get().uri("/events/probe/limit?limit=0").with(admin()))
        .hasStatus(400)
        .bodyJson()
        .isLenientlyEqualTo("{\"error_detail\":{\"code\":\"GEN_VALIDATION_ERROR\"}}");
  }

  @Test
  void missingParameterIsGenMissingParameter() {
    assertThat(mvc.get().uri("/events/probe/param").with(admin()))
        .hasStatus(400)
        .bodyJson()
        .isLenientlyEqualTo("{\"error_detail\":{\"code\":\"GEN_MISSING_PARAMETER\"}}");
  }

  @Test
  void oversizedUploadIsGenPayloadTooLarge() {
    assertThat(mvc.get().uri("/events/probe/upload").with(admin()))
        .hasStatus(413)
        .bodyJson()
        .isLenientlyEqualTo("{\"error_detail\":{\"code\":\"GEN_PAYLOAD_TOO_LARGE\"}}");
  }

  @Test
  void unauthenticatedRequestsGetTheEnvelopeToo() {
    assertThat(mvc.get().uri("/events/probe/locked"))
        .hasStatus(401)
        .bodyJson()
        .isStrictlyEqualTo(
            "{\"error\":\"no verified client certificate identity\",\"error_detail\":"
                + "{\"code\":\"AUTH_MISSING_PRINCIPAL\","
                + "\"message\":\"no verified client certificate identity\","
                + "\"details\":null}}");
  }
}
