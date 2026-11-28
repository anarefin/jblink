package com.jblink.ledger.web.validation;

import jakarta.validation.Constraint;
import jakarta.validation.Payload;
import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** The rules of {@code POST /balance-monitors} (Jblink {@code ValidateCreateBalanceMonitor}). */
@Documented
@Constraint(validatedBy = CreateBalanceMonitorValidator.class)
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface ValidCreateBalanceMonitor {

  String message() default "invalid balance monitor";

  Class<?>[] groups() default {};

  Class<? extends Payload>[] payload() default {};
}
