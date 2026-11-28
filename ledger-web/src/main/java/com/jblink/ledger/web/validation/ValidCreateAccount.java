package com.jblink.ledger.web.validation;

import jakarta.validation.Constraint;
import jakarta.validation.Payload;
import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * The cross-field rules of {@code POST /accounts} (05 §8; Jblink {@code ValidateCreateAccount}),
 * each reported on the field it concerns.
 */
@Documented
@Constraint(validatedBy = CreateAccountValidator.class)
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface ValidCreateAccount {

  String message() default "invalid account";

  Class<?>[] groups() default {};

  Class<? extends Payload>[] payload() default {};
}
