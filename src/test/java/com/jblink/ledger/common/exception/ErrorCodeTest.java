package com.jblink.ledger.common.exception;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Arrays;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** 06 §3 catalogue and the 06 §2 legacy aliases (Jblink {@code internal/apierror/codes.go}). */
class ErrorCodeTest {

  @ParameterizedTest
  @CsvSource({
    "GEN_MALFORMED_REQUEST, 400",
    "GEN_VALIDATION_ERROR, 400",
    "GEN_MISSING_PARAMETER, 400",
    "GEN_BAD_REQUEST, 400",
    "GEN_NOT_FOUND, 404",
    "GEN_CONFLICT, 409",
    "GEN_RESOURCE_LOCKED, 423",
    "GEN_PAYLOAD_TOO_LARGE, 413",
    "GEN_RATE_LIMITED, 429",
    "GEN_INTERNAL, 500",
    "AUTH_MISSING_PRINCIPAL, 401",
    "AUTH_INSUFFICIENT_PERMISSIONS, 403",
    "AUTH_UNKNOWN_RESOURCE, 403",
    "AUTH_METRICS_DISABLED, 403",
    "TXN_INSUFFICIENT_FUNDS, 400",
    "TXN_DUPLICATE_REFERENCE, 409",
    "TXN_IDEMPOTENCY_MISMATCH, 409",
    "TXN_ALREADY_REFUNDED, 409",
    "TXN_ALREADY_REVERSED, 409",
    "BAL_HISTORY_NOT_FOUND, 404",
    "BAL_ALREADY_HOT, 409",
    "BAL_HAS_INFLIGHT, 409",
    "LGR_DUPLICATE, 409",
    "RECON_UPLOAD_HOST_NOT_ALLOWED, 400",
    "RECON_START_FAILED, 500",
    "META_INVALID_ENTITY_ID, 400",
    "QUEUE_BACKPRESSURE, 503",
  })
  void eachCodeCarriesItsCatalogueStatus(String name, int status) {
    assertThat(ErrorCode.valueOf(name).status()).isEqualTo(status);
  }

  @Test
  void theFullCatalogueIsDefined() {
    // 06 §3 lists 82 codes, including the new TXN_IDEMPOTENCY_MISMATCH. jledger ticket 04 removed
    // the 3 ACC_* and 4 SRCH_* codes; jledger 06
    // added TXN_ALREADY_REVERSED; jledger 02 removed ADMIN_BACKUP_FAILED; jledger 03 removed
    // AUTH_MASTER_KEY_REQUIRED and the three HOOK_*; jledger 05 removed the 7 IDT_*; jledger 15
    // added BAL_ALREADY_HOT and BAL_HAS_INFLIGHT. The single-tenant rewrite removed the 3 TENANT_*
    // codes and the 8 API-key codes (AUTH_*_API_KEY, APIKEY_*, AUTH_CROSS_OWNER_ACCESS,
    // AUTH_SCOPE_ESCALATION).
    assertThat(ErrorCode.values()).hasSize(56);
  }

  @ParameterizedTest
  @CsvSource({
    "NOT_FOUND, GEN_NOT_FOUND",
    "CONFLICT, GEN_CONFLICT",
    "BAD_REQUEST, GEN_BAD_REQUEST",
    "INVALID_INPUT, GEN_BAD_REQUEST",
    "INTERNAL_SERVER_ERROR, GEN_INTERNAL",
    "RATE_LIMITED, GEN_RATE_LIMITED",
    "TXN_NOT_FOUND, TXN_NOT_FOUND",
  })
  void legacyCodesAreAcceptedOnlyAsAliases(String raw, ErrorCode canonical) {
    assertThat(ErrorCode.parse(raw)).isEqualTo(canonical);
  }

  @Test
  void legacyCodesAreNeverEmitted() {
    assertThat(Arrays.stream(ErrorCode.values()).map(Enum::name))
        .doesNotContain(
            "NOT_FOUND",
            "CONFLICT",
            "BAD_REQUEST",
            "INVALID_INPUT",
            "INTERNAL_SERVER_ERROR",
            "RATE_LIMITED");
  }

  @Test
  void unknownCodesAreRejected() {
    assertThatThrownBy(() -> ErrorCode.parse("NOPE")).isInstanceOf(IllegalArgumentException.class);
  }
}
