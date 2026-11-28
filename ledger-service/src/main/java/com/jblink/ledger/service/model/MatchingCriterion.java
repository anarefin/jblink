package com.jblink.ledger.service.model;

import java.math.BigDecimal;
import org.jspecify.annotations.Nullable;

/**
 * One criterion of a matching rule (01 §3.10, 08 §5.2), Jblink {@code model.MatchingCriteria}.
 *
 * @param field {@code amount}, {@code date}, {@code description}, {@code reference} or {@code
 *     currency}
 * @param operator {@code equals}, {@code greater_than}, {@code less_than} or {@code contains}
 * @param allowableDrift amount: a fraction 0–1; date: seconds; contains: a similarity percentage
 *     0–100. {@code null} means 0
 */
public record MatchingCriterion(
    String field,
    String operator,
    @Nullable String value,
    @Nullable String pattern,
    @Nullable BigDecimal allowableDrift) {}
