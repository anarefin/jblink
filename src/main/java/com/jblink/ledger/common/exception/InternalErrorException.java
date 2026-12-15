package com.jblink.ledger.common.exception;

import org.jspecify.annotations.Nullable;

/**
 * A server-side failure (500). For {@code GEN_INTERNAL} the client only ever sees {@code "internal
 * server error"}.
 */
public non-sealed class InternalErrorException extends LedgerException {

  static final int STATUS = 500;

  public InternalErrorException(String message) {
    this(ErrorCode.GEN_INTERNAL, message);
  }

  public InternalErrorException(ErrorCode code, String message) {
    this(code, message, null, null);
  }

  public InternalErrorException(ErrorCode code, String message, @Nullable Object details) {
    this(code, message, details, null);
  }

  public InternalErrorException(
      ErrorCode code, String message, @Nullable Object details, @Nullable Throwable cause) {
    super(code, STATUS, message, details, cause);
  }
}
