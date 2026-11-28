package com.jblink.ledger.web.advice;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * The error envelope a controller's {@link com.jblink.ledger.common.exception.LedgerException}s are
 * answered with (06 §1), read by {@link LedgerExceptionHandler}. Without it the standard envelope
 * applies.
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface ErrorShape {

  Shape value();

  /** The 06 §1 shapes beside the standard one. */
  enum Shape {
    /**
     * Hooks (Jblink {@code respondBareAPIError}): {@code {code, message, details, error_detail}};
     * an unreadable body is {@code HOOK_INVALID "invalid hook data"}.
     */
    BARE,
    /**
     * Backup (Jblink {@code respondNestedAPIError}): {@code {"error": {code, message, details},
     * "error_detail": {…}}}.
     */
    NESTED
  }
}
