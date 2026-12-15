package com.jblink.ledger.common.exception;

import org.jspecify.annotations.Nullable;

/** The request conflicts with the resource's current state (409). */
public non-sealed class ConflictException extends LedgerException {

  static final int STATUS = 409;

  public ConflictException(String message) {
    this(ErrorCode.GEN_CONFLICT, message);
  }

  public ConflictException(ErrorCode code, String message) {
    this(code, message, null, null);
  }

  public ConflictException(ErrorCode code, String message, @Nullable Object details) {
    this(code, message, details, null);
  }

  public ConflictException(
      ErrorCode code, String message, @Nullable Object details, @Nullable Throwable cause) {
    super(code, STATUS, message, details, cause);
  }
}
