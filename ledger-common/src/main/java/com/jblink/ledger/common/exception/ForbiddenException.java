package com.jblink.ledger.common.exception;

import org.jspecify.annotations.Nullable;

/** The caller may not do this (403). */
public non-sealed class ForbiddenException extends LedgerException {

  static final int STATUS = 403;

  public ForbiddenException(String message) {
    this(ErrorCode.AUTH_INSUFFICIENT_PERMISSIONS, message);
  }

  public ForbiddenException(ErrorCode code, String message) {
    this(code, message, null, null);
  }

  public ForbiddenException(ErrorCode code, String message, @Nullable Object details) {
    this(code, message, details, null);
  }

  public ForbiddenException(
      ErrorCode code, String message, @Nullable Object details, @Nullable Throwable cause) {
    super(code, STATUS, message, details, cause);
  }
}
