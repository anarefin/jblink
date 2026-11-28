package com.jblink.ledger.common.enums;

/**
 * A stored transaction status (03 §2). {@code COMMIT} is an action, never a status: a commit is
 * stored as {@link #APPLIED}.
 */
public enum TransactionStatus {
  QUEUED,
  SCHEDULED,
  APPLIED,
  INFLIGHT,
  VOID,
  REJECTED
}
