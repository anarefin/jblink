package com.jblink.ledger.web.validation;

import jakarta.validation.Constraint;
import jakarta.validation.Payload;
import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * The rules of {@code POST /transactions} (05 §6.1; Jblink {@code ValidateRecordTransaction}), each
 * reported on the field it concerns.
 */
@Documented
@Constraint(validatedBy = RecordTransactionValidator.class)
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface ValidRecordTransaction {

  String message() default "invalid transaction";

  Class<?>[] groups() default {};

  Class<? extends Payload>[] payload() default {};
}
