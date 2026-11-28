package com.jblink.ledger.service.model;

/**
 * An overdue SCHEDULED parent: what the sweeper needs to enqueue its task again (04 §5).
 *
 * @param source the source balance, the partition key
 */
public record OverdueScheduled(String transactionId, String source) {}
