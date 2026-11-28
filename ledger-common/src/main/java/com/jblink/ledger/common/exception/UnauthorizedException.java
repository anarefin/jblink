package com.jblink.ledger.common.exception;

import org.jspecify.annotations.Nullable;

/** The caller could not be authenticated (401). */
public non-sealed class UnauthorizedException extends LedgerException {

  static final int STATUS = 401;

  public UnauthorizedException(String message) {
    this(ErrorCode.AUTH_MISSING_PRINCIPAL, message);
  }

  public UnauthorizedException(ErrorCode code, String message) {
    this(code, message, null, null);
  }

  public UnauthorizedException(ErrorCode code, String message, @Nullable Object details) {
    this(code, message, details, null);
  }

  public UnauthorizedException(
      ErrorCode code, String message, @Nullable Object details, @Nullable Throwable cause) {
    super(code, STATUS, message, details, cause);
  }
}
