package com.jblink.ledger.common.exception;

import java.util.Map;

/**
 * The stable error catalogue (06 §3, port of Jblink {@code internal/apierror/codes.go}). Each code
 * carries the HTTP status it is answered with. {@code error_detail.code} is the field clients
 * branch on; messages are for display only.
 */
public enum ErrorCode {
  GEN_MALFORMED_REQUEST(400),
  GEN_VALIDATION_ERROR(400),
  GEN_MISSING_PARAMETER(400),
  GEN_BAD_REQUEST(400),
  GEN_NOT_FOUND(404),
  GEN_CONFLICT(409),
  GEN_RESOURCE_LOCKED(423),
  GEN_PAYLOAD_TOO_LARGE(413),
  GEN_RATE_LIMITED(429),
  GEN_INTERNAL(500),
  AUTH_MISSING_API_KEY(401),
  AUTH_INVALID_API_KEY(401),
  AUTH_EXPIRED_API_KEY(401),
  AUTH_MISSING_PRINCIPAL(401),
  AUTH_INVALID_BEARER_TOKEN(401),
  AUTH_METRICS_TOKEN_REQUIRED(401),
  AUTH_INSUFFICIENT_PERMISSIONS(403),
  AUTH_UNKNOWN_RESOURCE(403),
  AUTH_MASTER_KEY_REQUIRED(403),
  AUTH_CROSS_OWNER_ACCESS(403),
  AUTH_SCOPE_ESCALATION(403),
  AUTH_METRICS_DISABLED(403),
  APIKEY_NOT_FOUND(404),
  APIKEY_OWNER_REQUIRED(400),
  APIKEY_INVALID(400),
  TXN_NOT_FOUND(404),
  TXN_INSUFFICIENT_FUNDS(400),
  TXN_INVALID_AMOUNT(400),
  TXN_PRECISION_NOT_INTEGER(400),
  TXN_INVALID_DISTRIBUTION(400),
  TXN_NOT_INFLIGHT(400),
  TXN_COMMIT_AMOUNT_EXCEEDED(400),
  TXN_INVALID_STATUS_ACTION(400),
  TXN_BULK_EMPTY(400),
  TXN_BULK_LIMIT_EXCEEDED(400),
  TXN_VALIDATION_ERROR(400),
  TXN_DUPLICATE_REFERENCE(409),
  /** New (D-13): the reference exists but the request fingerprint differs. */
  TXN_IDEMPOTENCY_MISMATCH(409),
  TXN_ALREADY_COMMITTED(409),
  TXN_ALREADY_VOIDED(409),
  TXN_ALREADY_REFUNDED(409),
  /** New (jledger 06, D-106): the transaction already has its reversal (or its refund). */
  TXN_ALREADY_REVERSED(409),
  BAL_NOT_FOUND(404),
  BAL_HISTORY_NOT_FOUND(404),
  BAL_MONITOR_NOT_FOUND(404),
  BAL_INVALID_TIMESTAMP(400),
  BAL_VALIDATION_ERROR(400),
  LGR_NOT_FOUND(404),
  LGR_DUPLICATE(409),
  ACC_NOT_FOUND(404),
  ACC_DUPLICATE(409),
  ACC_GENERATION_FAILED(500),
  IDT_NOT_FOUND(404),
  IDT_VALIDATION_ERROR(400),
  IDT_FIELD_NOT_TOKENIZABLE(400),
  IDT_FIELD_NOT_TOKENIZED(400),
  IDT_FIELD_NOT_FOUND(400),
  IDT_FIELD_ALREADY_TOKENIZED(409),
  IDT_TOKENIZATION_DISABLED(403),
  RECON_NOT_FOUND(404),
  RECON_RULE_NOT_FOUND(404),
  RECON_UPLOAD_FAILED(400),
  RECON_UPLOAD_URL_INVALID(400),
  RECON_UPLOAD_HOST_NOT_ALLOWED(400),
  RECON_RULE_INVALID(400),
  RECON_MATCHING_RULES_REQUIRED(400),
  RECON_EXTERNAL_TXNS_REQUIRED(400),
  RECON_UPLOAD_PROCESSING_FAILED(500),
  RECON_START_FAILED(500),
  META_ENTITY_NOT_FOUND(404),
  META_UNSUPPORTED_ENTITY(400),
  META_INVALID_ENTITY_ID(400),
  HOOK_NOT_FOUND(404),
  HOOK_INVALID(400),
  HOOK_OPERATION_FAILED(500),
  QUEUE_BACKPRESSURE(503),
  SRCH_QUERY_INVALID(400),
  SRCH_FAILED(500),
  SRCH_REINDEX_IN_PROGRESS(409),
  SRCH_REINDEX_NOT_STARTED(404),
  ADMIN_BACKUP_FAILED(500),
  /** New: platform admin API only. */
  TENANT_NOT_FOUND(404),
  /** New: any call by a suspended tenant. */
  TENANT_SUSPENDED(403);

  /**
   * Jblink's pre-catalogue generic codes (06 §2). They are accepted as input only and are never
   * emitted: responses always carry the canonical code.
   */
  private static final Map<String, ErrorCode> LEGACY_ALIASES =
      Map.of(
          "NOT_FOUND", GEN_NOT_FOUND,
          "CONFLICT", GEN_CONFLICT,
          "BAD_REQUEST", GEN_BAD_REQUEST,
          "INVALID_INPUT", GEN_BAD_REQUEST,
          "INTERNAL_SERVER_ERROR", GEN_INTERNAL,
          "RATE_LIMITED", GEN_RATE_LIMITED);

  private final int status;

  ErrorCode(int status) {
    this.status = status;
  }

  /** The HTTP status this code is answered with. */
  public int status() {
    return status;
  }

  /**
   * Resolves a code name, normalising the legacy aliases to their canonical code.
   *
   * @throws IllegalArgumentException when the name is neither a catalogue code nor an alias
   */
  public static ErrorCode parse(String code) {
    ErrorCode alias = LEGACY_ALIASES.get(code);
    return alias != null ? alias : valueOf(code);
  }
}
