package com.jblink.ledger.queue.consumer;

import com.jblink.ledger.service.model.TransactionTask;
import org.jspecify.annotations.Nullable;

/**
 * What a partition consumer does with a message whose processing failed (04 §3.4). Nothing was
 * committed for it. Ticket 14's {@link LeaveUnacknowledged} leaves it pending, so {@code
 * XAUTOCLAIM} redelivers it after the visibility timeout; the default bean is ticket 15's {@link
 * RetryRejectPolicy}: retry, retry stream, reject and dead letter.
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

  /**
   * Handles at most one due message this policy parked for {@code partition} (ticket 15's retry
   * stream, ADR 0002). The partition's consumer calls it between messages, on its own thread, so
   * only the lease holder runs it. A Redis failure is thrown, and the parked message stays.
   *
   * @return whether a message was handled (the consumer then asks again)
   */
  default boolean handleDueRetry(int partition) {
    return false;
  }
}
