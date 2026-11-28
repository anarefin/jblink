package com.jblink.ledger.persistence.entity;

import java.time.Instant;

/** A row of {@code ledger.lineage_mappings} (02 §2.14): one provider of one tracked balance. */
public record LineageMappingRow(
    String balanceId,
    String provider,
    String shadowBalanceId,
    String aggregateBalanceId,
    String identityId,
    Instant createdAt) {}
