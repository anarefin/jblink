package com.jblink.ledger.testsupport;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.springframework.boot.test.context.TestComponent;

/**
 * Marks a test-only {@code @SpringBootApplication} that boots one layer slice (persistence,
 * service, queue) instead of the whole ledger.
 *
 * <ul>
 *   <li>It is a {@link TestComponent}, so no other component scan (in particular {@code
 *       LedgerApplication}'s, in the full-application ITs) picks it up.
 *   <li>{@link SliceTestConfigIsolation} keeps {@code application.yml} out of its context and
 *       leaves OTLP export off. The slices are configured by their tests and the property defaults,
 *       not by the deployment settings of the full application.
 * </ul>
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Documented
@TestComponent
public @interface SliceTestApplication {}
