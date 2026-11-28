/**
 * The shared filter DSL request model (05 §13), a port of Jblink {@code internal/filter} parsing
 * and {@code api/filter_helper.go}. Pure data and parsing: the per-entity field whitelists and the
 * SQL compiler live in {@code persistence.specification}.
 */
@NullMarked
package com.jblink.ledger.common.filter;

import org.jspecify.annotations.NullMarked;
