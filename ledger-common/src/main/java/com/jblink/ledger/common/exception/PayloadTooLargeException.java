package com.jblink.ledger.common.exception;

import org.jspecify.annotations.Nullable;

/** The request body or upload is too large (413). */
public non-sealed class PayloadTooLargeException extends LedgerException {

  static final int STATUS = 413;

  public PayloadTooLargeException(String message) {
    this(ErrorCode.GEN_PAYLOAD_TOO_LARGE, message);
  }

  public PayloadTooLargeException(ErrorCode code, String message) {
    this(code, message, null, null);
  }

  public PayloadTooLargeException(ErrorCode code, String message, @Nullable Object details) {
    this(code, message, details, null);
  }

  public PayloadTooLargeException(
      ErrorCode code, String message, @Nullable Object details, @Nullable Throwable cause) {
    super(code, STATUS, message, details, cause);
  }
}
