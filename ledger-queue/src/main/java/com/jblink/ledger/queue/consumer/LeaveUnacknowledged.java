package com.jblink.ledger.queue.consumer;

import com.jblink.ledger.common.exception.LedgerException;
import com.jblink.ledger.service.model.TransactionTask;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Ticket 14's failure policy: every failure (insufficient funds, lock contention, validation,
 * malformed entry, any other error) is logged and left pending for redelivery. Only ids and error
 * codes are logged, never amounts or parties.
 */
public class LeaveUnacknowledged implements FailurePolicy {

  private static final Logger log = LoggerFactory.getLogger(LeaveUnacknowledged.class);

  @Override
  public Disposition onFailure(
      PartitionMessage message, @Nullable TransactionTask task, RuntimeException failure) {
    String reason =
        failure instanceof LedgerException le
            ? le.code().name()
            : failure.getClass().getSimpleName();
    log.warn(
        "queued transaction task {} on partition {} failed ({}); left for redelivery: {}",
        task == null ? message.id() : task.transactionId(),
        message.partition(),
        reason,
        failure.getMessage());
    return Disposition.LEAVE_PENDING;
  }
}
