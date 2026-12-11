package com.jblink.ledger.persistence.repository;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks a repository, or a value row a repository returns, that reads no tenant table (for example
 * the health probe, or {@code BalanceShardRepository.ShardRow}), so the 07 §2 ArchUnit rule lets
 * services call it outside a transaction.
 */
@Documented
@Retention(RetentionPolicy.CLASS)
@Target(ElementType.TYPE)
public @interface TouchesNoTenantTable {}
