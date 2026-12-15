package com.jblink.ledger.common.exception;

import org.jspecify.annotations.Nullable;

/** The service is shedding load (503). */
public non-sealed class ServiceUnavailableException extends LedgerException {

  static final int STATUS = 503;

  public ServiceUnavailableException(String message) {
    this(ErrorCode.QUEUE_BACKPRESSURE, message);
  }

  public ServiceUnavailableException(ErrorCode code, String message) {
    this(code, message, null, null);
  }

  public ServiceUnavailableException(ErrorCode code, String message, @Nullable Object details) {
    this(code, message, details, null);
  }

  public ServiceUnavailableException(
      ErrorCode code, String message, @Nullable Object details, @Nullable Throwable cause) {
    super(code, STATUS, message, details, cause);
  }
}
