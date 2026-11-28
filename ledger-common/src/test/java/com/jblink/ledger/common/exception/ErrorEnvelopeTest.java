package com.jblink.ledger.common.exception;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** Port of the envelope-shape scenarios in Jblink {@code api/errors_test.go} (06 §1). */
class ErrorEnvelopeTest {

  private final JsonMapper json = JsonMapper.builder().build();

  @Test
  void respondCodeDualPayload() {
    String body =
        json.writeValueAsString(
            ErrorEnvelope.standard(ErrorCode.TXN_NOT_FOUND, "transaction not found", null));

    assertThat(body)
        .isEqualTo(
            "{\"error\":\"transaction not found\",\"error_detail\":"
                + "{\"code\":\"TXN_NOT_FOUND\",\"message\":\"transaction not found\","
                + "\"details\":null}}");
  }

  @Test
  void respondCodeLegacyKeyAndValue() {
    List<String> parseErrors = List.of("bad filter a", "bad filter b");

    Map<String, Object> body =
        ErrorEnvelope.legacyErrors(
            ErrorCode.GEN_VALIDATION_ERROR, "invalid filters", parseErrors, parseErrors);

    assertThat(body).doesNotContainKey("error").containsEntry("errors", parseErrors);
    assertThat(detail(body))
        .containsEntry("code", "GEN_VALIDATION_ERROR")
        .containsEntry("message", "invalid filters")
        .containsEntry("details", parseErrors);
  }

  @Test
  void respondBareApiErrorShape() {
    Map<String, Object> body =
        ErrorEnvelope.bare(ErrorCode.HOOK_INVALID, "invalid hook data", null);

    assertThat(body.keySet()).containsExactly("code", "message", "details", "error_detail");
    // Legacy codes are never emitted: the historical top-level code is the canonical one.
    assertThat(body)
        .containsEntry("code", "HOOK_INVALID")
        .containsEntry("message", "invalid hook data");
    assertThat(detail(body)).containsEntry("code", "HOOK_INVALID");
  }

  @Test
  void respondNestedApiErrorShape() {
    Map<String, Object> body =
        ErrorEnvelope.nested(ErrorCode.ADMIN_BACKUP_FAILED, "Failed to backup database", null);

    assertThat(body.keySet()).containsExactly("error", "error_detail");
    @SuppressWarnings("unchecked")
    Map<String, Object> legacy = (Map<String, Object>) body.get("error");
    assertThat(legacy)
        .containsEntry("code", "ADMIN_BACKUP_FAILED")
        .containsEntry("message", "Failed to backup database");
    assertThat(detail(body)).containsEntry("code", "ADMIN_BACKUP_FAILED");
  }

  @Test
  void ofExceptionUsesItsCodeMessageAndDetails() {
    Map<String, Object> body = ErrorEnvelope.of(new IdempotencyMismatchException("txn_1", "ref_1"));

    assertThat(detail(body))
        .containsEntry("code", "TXN_IDEMPOTENCY_MISMATCH")
        .containsEntry("details", Map.of("transaction_id", "txn_1", "reference", "ref_1"));
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> detail(Map<String, Object> body) {
    return (Map<String, Object>) body.get("error_detail");
  }
}
