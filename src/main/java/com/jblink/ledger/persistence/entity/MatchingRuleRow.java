package com.jblink.ledger.persistence.entity;

import java.time.Instant;
import org.jspecify.annotations.Nullable;

/**
 * A row of {@code ledger.matching_rules} (02 §2.13).
 *
 * @param criteria the {@code criteria} JSONB as text; the service owns its shape
 */
public record MatchingRuleRow(
    String ruleId,
    String name,
    @Nullable String description,
    String criteria,
    Instant createdAt,
    Instant updatedAt) {}
