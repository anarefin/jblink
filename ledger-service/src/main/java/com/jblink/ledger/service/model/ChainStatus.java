package com.jblink.ledger.service.model;

import java.time.Instant;

/**
 * One tenant's chain at a glance, for the {@code ledger.chain.*} gauges (09 §2).
 *
 * @param headSeq {@code chain_state.last_seq}
 * @param updatedAt when the chain last advanced (or was created)
 * @param backlog unsealed rows created before the cutoff asked for
 */
public record ChainStatus(String tenantId, long headSeq, Instant updatedAt, long backlog) {}
