package com.jblink.ledger.web.validation;

import jakarta.validation.Constraint;
import jakarta.validation.Payload;
import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * The cross-field rules of {@code POST /balances} (01 §3.2, D-15; Jblink {@code
 * ValidateCreateBalance}), each reported on the field it concerns.
 */
@Documented
@Constraint(validatedBy = CreateBalanceValidator.class)
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface ValidCreateBalance {

  String message() default "invalid balance";

  Class<?>[] groups() default {};

  Class<? extends Payload>[] payload() default {};
}
