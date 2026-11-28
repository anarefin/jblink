package com.jblink.ledger.service.model;

/**
 * Published inside the transaction that created, updated or deleted one of {@code tenantId}'s hooks
 * (ticket 27): the hook cache evicts the tenant's entries once it commits (08 §2).
 */
public record HooksChanged(String tenantId) {}
