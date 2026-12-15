package com.jblink.ledger.common.exception;

import org.jspecify.annotations.Nullable;

/** The resource does not exist (404). */
public non-sealed class NotFoundException extends LedgerException {

  static final int STATUS = 404;

  public NotFoundException(String message) {
    this(ErrorCode.GEN_NOT_FOUND, message);
  }

  public NotFoundException(ErrorCode code, String message) {
    this(code, message, null, null);
  }

  public NotFoundException(ErrorCode code, String message, @Nullable Object details) {
    this(code, message, details, null);
  }

  public NotFoundException(
      ErrorCode code, String message, @Nullable Object details, @Nullable Throwable cause) {
    super(code, STATUS, message, details, cause);
  }
}
