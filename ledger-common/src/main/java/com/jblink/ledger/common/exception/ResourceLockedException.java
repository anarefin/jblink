package com.jblink.ledger.common.exception;

import org.jspecify.annotations.Nullable;

/**
 * A balance lock was not acquired in time (423). Nothing was persisted, so the request is safe to
 * retry unchanged; the response carries {@code Retry-After: 1} (04 §2).
 */
public non-sealed class ResourceLockedException extends LedgerException {

  static final int STATUS = 423;

  public ResourceLockedException(String message) {
    this(ErrorCode.GEN_RESOURCE_LOCKED, message);
  }

  public ResourceLockedException(ErrorCode code, String message) {
    this(code, message, null, null);
  }

  public ResourceLockedException(ErrorCode code, String message, @Nullable Object details) {
    this(code, message, details, null);
  }

  public ResourceLockedException(
      ErrorCode code, String message, @Nullable Object details, @Nullable Throwable cause) {
    super(code, STATUS, message, details, cause);
  }
}
