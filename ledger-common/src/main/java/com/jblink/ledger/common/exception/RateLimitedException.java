package com.jblink.ledger.common.exception;

import org.jspecify.annotations.Nullable;

/** Rate limit hit, or the async bulk concurrency cap was reached (429). */
public non-sealed class RateLimitedException extends LedgerException {

  static final int STATUS = 429;

  public RateLimitedException(String message) {
    this(ErrorCode.GEN_RATE_LIMITED, message);
  }

  public RateLimitedException(ErrorCode code, String message) {
    this(code, message, null, null);
  }

  public RateLimitedException(ErrorCode code, String message, @Nullable Object details) {
    this(code, message, details, null);
  }

  public RateLimitedException(
      ErrorCode code, String message, @Nullable Object details, @Nullable Throwable cause) {
    super(code, STATUS, message, details, cause);
  }
}
