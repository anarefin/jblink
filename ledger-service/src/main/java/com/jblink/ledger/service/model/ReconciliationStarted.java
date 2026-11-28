package com.jblink.ledger.service.model;

/**
 * Published inside the transaction that records a new run; a worker on the same instance listens
 * after commit to start it at once instead of on its next poll.
 */
public record ReconciliationStarted(String tenantId, String reconciliationId) {}
