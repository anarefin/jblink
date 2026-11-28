package com.jblink.ledger.queue.consumer;

import com.jblink.ledger.service.model.TransactionTask;
import org.jspecify.annotations.Nullable;

/**
 * What a partition consumer does with a message whose processing failed (04 §3.4). Nothing was
 * committed for it. Ticket 14's {@link LeaveUnacknowledged} leaves it pending, so {@code
 * XAUTOCLAIM} redelivers it after the visibility timeout; ticket 15 replaces the bean with the
 * retry, retry-stream and reject policy.
 */
public interface FailurePolicy {

  /** Whether the consumer acknowledges the message after this policy ran. */
  enum Disposition {
    /** The policy dealt with the message (rejected, dead-lettered or moved): {@code XACK} it. */
    ACKNOWLEDGE,
    /** Leave it pending for redelivery. */
    LEAVE_PENDING
  }

  /**
   * Handles a failed message.
   *
   * @param task the task, or {@code null} when the entry could not be read as one
   * @param failure why it failed
   */
  Disposition onFailure(
      PartitionMessage message, @Nullable TransactionTask task, RuntimeException failure);
}
