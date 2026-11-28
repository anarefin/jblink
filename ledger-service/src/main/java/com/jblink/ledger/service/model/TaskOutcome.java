package com.jblink.ledger.service.model;

import org.jspecify.annotations.Nullable;

/**
 * What processing one queued-transaction task did (04 §3.3, §3.4). The partition consumer
 * acknowledges {@link Kind#APPLIED} and {@link Kind#ALREADY_PROCESSED}; a {@link Kind#FAILED}
 * outcome goes to the consumer's failure policy (left for redelivery until ticket 15 adds retry and
 * reject).
 *
 * @param queueCopy the row written, for {@link Kind#APPLIED}
 * @param failure why the task failed, for {@link Kind#FAILED}; nothing was committed
 */
public record TaskOutcome(
    Kind kind, @Nullable Transaction queueCopy, @Nullable RuntimeException failure) {

  public enum Kind {
    /** The queue copy was committed with its balance effect. */
    APPLIED,
    /** A terminal child or the copy's reference already existed (CG-2): no effect. */
    ALREADY_PROCESSED,
    /** Nothing was committed; see {@link #failure()}. */
    FAILED
  }

  public static TaskOutcome applied(Transaction queueCopy) {
    return new TaskOutcome(Kind.APPLIED, queueCopy, null);
  }

  public static TaskOutcome alreadyProcessed() {
    return new TaskOutcome(Kind.ALREADY_PROCESSED, null, null);
  }

  public static TaskOutcome failed(RuntimeException failure) {
    return new TaskOutcome(Kind.FAILED, null, failure);
  }

  /** The outcome is committed (or there was nothing to do), so the message may be acknowledged. */
  public boolean acknowledge() {
    return kind != Kind.FAILED;
  }
}
