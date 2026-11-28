package com.jblink.ledger.service.model;

/**
 * An overdue SCHEDULED parent: what the sweeper needs to enqueue its task again (04 §5).
 *
 * @param partitionBalanceId the balance its ENQUEUE event was partitioned by: its own source, or
 *     for a refund enqueued behind its original the original's source (ticket 22)
 */
public record OverdueScheduled(String transactionId, String partitionBalanceId) {}
