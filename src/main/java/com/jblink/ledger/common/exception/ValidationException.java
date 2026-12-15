package com.jblink.ledger.common.exception;

import org.jspecify.annotations.Nullable;

/** A request the ledger refuses as invalid (400). */
public non-sealed class ValidationException extends LedgerException {

  static final int STATUS = 400;

  public ValidationException(String message) {
    this(ErrorCode.GEN_VALIDATION_ERROR, message);
  }

  public ValidationException(ErrorCode code, String message) {
    this(code, message, null, null);
  }

  public ValidationException(ErrorCode code, String message, @Nullable Object details) {
    this(code, message, details, null);
  }

  public ValidationException(
      ErrorCode code, String message, @Nullable Object details, @Nullable Throwable cause) {
    super(code, STATUS, message, details, cause);
  }
}
