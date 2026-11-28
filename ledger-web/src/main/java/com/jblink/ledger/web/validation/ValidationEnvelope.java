package com.jblink.ledger.web.validation;

import com.jblink.ledger.common.exception.ErrorCode;
import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Declares how Bean Validation failures on a request DTO are reported (06 §1-§2). Without it a
 * failure is {@code GEN_VALIDATION_ERROR} under the {@code error} key.
 *
 * <p>Transaction, ledger, balance and account requests set {@code legacyErrorsKey = true}: Jblink
 * answers those with the top-level {@code errors} key (the field-to-message map) instead of {@code
 * error}.
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface ValidationEnvelope {

  /**
   * The code to report, {@code GEN_VALIDATION_ERROR} or the entity's {@code *_VALIDATION_ERROR}.
   */
  ErrorCode code() default ErrorCode.GEN_VALIDATION_ERROR;

  /** Whether the body uses Jblink's legacy top-level {@code errors} key. */
  boolean legacyErrorsKey() default false;
}
