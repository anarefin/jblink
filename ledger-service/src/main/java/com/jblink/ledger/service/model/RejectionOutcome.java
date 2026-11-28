package com.jblink.ledger.service.model;

import org.jspecify.annotations.Nullable;

/**
 * What {@link com.jblink.ledger.service.QueuedTransactionRejecter#reject} did.
 *
 * @param rejected the REJECTED queue copy, for {@link Kind#REJECTED}
 */
public record RejectionOutcome(Kind kind, @Nullable Transaction rejected) {

  public enum Kind {
    /** The REJECTED copy and its webhook event were committed. */
    REJECTED,
    /** A terminal child or the copy's reference already existed (CG-2): nothing written. */
    ALREADY_PROCESSED,
    /** There is no QUEUED or SCHEDULED parent to reject: nothing can ever be written for it. */
    NOT_REJECTABLE
  }

  public static RejectionOutcome rejected(Transaction copy) {
    return new RejectionOutcome(Kind.REJECTED, copy);
  }

  public static RejectionOutcome alreadyProcessed() {
    return new RejectionOutcome(Kind.ALREADY_PROCESSED, null);
  }

  public static RejectionOutcome notRejectable() {
    return new RejectionOutcome(Kind.NOT_REJECTABLE, null);
  }
}
