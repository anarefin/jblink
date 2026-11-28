package com.jblink.ledger.common.exception;

import org.jspecify.annotations.Nullable;

/**
 * Root of every error the API reports (06 §2, D-3). Each family is one HTTP status, and each
 * instance carries its own {@link ErrorCode}; the response code is never derived from the message
 * text. Families are {@code non-sealed} so later tickets can add specific subclasses (for example
 * {@link IdempotencyMismatchException}).
 */
public abstract sealed class LedgerException extends RuntimeException
    permits ValidationException,
        UnauthorizedException,
        ForbiddenException,
        NotFoundException,
        ConflictException,
        PayloadTooLargeException,
        ResourceLockedException,
        RateLimitedException,
        InternalErrorException,
        ServiceUnavailableException {

  private final ErrorCode code;
  private final transient @Nullable Object details;

  LedgerException(
      ErrorCode code,
      int familyStatus,
      String message,
      @Nullable Object details,
      @Nullable Throwable cause) {
    super(message, cause);
    if (code.status() != familyStatus) {
      throw new IllegalArgumentException(
          code
              + " answers "
              + code.status()
              + ", not "
              + familyStatus
              + " as "
              + getClass().getSimpleName()
              + " does");
    }
    this.code = code;
    this.details = details;
  }

  /** The catalogue code, which also fixes the HTTP status. */
  public final ErrorCode code() {
    return code;
  }

  /** Structured context for {@code error_detail.details}, or {@code null}. */
  public @Nullable Object details() {
    return details;
  }

  @Override
  public String getMessage() {
    String message = super.getMessage();
    return message == null ? "" : message;
  }
}
