package com.jblink.ledger.common.exception;

import java.util.LinkedHashMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * The Jblink-compatible error bodies (06 §1, port of Jblink {@code api/errors.go}). Every shape
 * carries {@code error_detail: {code, message, details}}; {@code details} is always present,
 * possibly {@code null}. Bodies are ordered maps so the key order matches Jblink's.
 */
public final class ErrorEnvelope {

  /** The only message a {@code GEN_INTERNAL} response ever carries (06 §1). */
  public static final String INTERNAL_MESSAGE = "internal server error";

  static final String ERROR_DETAIL = "error_detail";

  private ErrorEnvelope() {}

  /** {@code {"error": message, "error_detail": {…}}}. */
  public static Map<String, Object> standard(
      ErrorCode code, String message, @Nullable Object details) {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("error", message);
    body.put(ERROR_DETAIL, detail(code, message, details));
    return body;
  }

  /**
   * The legacy validation shape used by transaction, ledger, balance and account requests: {@code
   * {"errors": <list or map of messages>, "error_detail": {…}}}.
   */
  public static Map<String, Object> legacyErrors(
      ErrorCode code, String message, Object errors, @Nullable Object details) {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("errors", errors);
    body.put(ERROR_DETAIL, detail(code, message, details));
    return body;
  }

  /** Hook endpoints: {@code {code, message, details, error_detail}}. */
  public static Map<String, Object> bare(ErrorCode code, String message, @Nullable Object details) {
    Map<String, Object> body = detail(code, message, details);
    body.put(ERROR_DETAIL, detail(code, message, details));
    return body;
  }

  /** Backup endpoints: {@code {"error": {code, message, details}, "error_detail": {…}}}. */
  public static Map<String, Object> nested(
      ErrorCode code, String message, @Nullable Object details) {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("error", detail(code, message, details));
    body.put(ERROR_DETAIL, detail(code, message, details));
    return body;
  }

  /** The standard shape for an exception, hiding the message of a {@code GEN_INTERNAL} error. */
  public static Map<String, Object> of(LedgerException e) {
    return standard(e.code(), clientMessage(e), e.details());
  }

  /** The message a client may see for this exception. */
  public static String clientMessage(LedgerException e) {
    return e.code() == ErrorCode.GEN_INTERNAL ? INTERNAL_MESSAGE : e.getMessage();
  }

  private static Map<String, Object> detail(
      ErrorCode code, String message, @Nullable Object details) {
    Map<String, Object> detail = new LinkedHashMap<>();
    detail.put("code", code.name());
    detail.put("message", message);
    detail.put("details", details);
    return detail;
  }
}
