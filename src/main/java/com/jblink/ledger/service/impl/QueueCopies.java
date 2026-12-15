package com.jblink.ledger.service.impl;

import com.jblink.ledger.common.enums.TransactionStatus;
import java.util.LinkedHashMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * The rows of the queued path (03 §1, §3 step 6; Jblink {@code createQueueCopy}, {@code
 * transaction_queue.go:435}).
 */
public final class QueueCopies {

  /** Set on the QUEUED parent to its own id (Jblink parity); the queue copy inherits it. */
  public static final String QUEUED_PARENT_TRANSACTION =
      com.jblink.ledger.service.domain.ServerOwnedFlags.QUEUED_PARENT_TRANSACTION;

  public static final String REFERENCE_SUFFIX = "_q";

  private QueueCopies() {}

  /** {@code parent} with {@code meta_data.QUEUED_PARENT_TRANSACTION = transaction_id}. */
  public static PreparedTransaction markedAsQueuedParent(PreparedTransaction parent) {
    Map<String, Object> metaData = new LinkedHashMap<>(parent.metaData());
    metaData.put(QUEUED_PARENT_TRANSACTION, parent.transactionId());
    return withIdentity(
        parent, parent.transactionId(), parent.parentTransaction(), parent.reference(), metaData);
  }

  /**
   * The queue copy a worker writes for {@code parent}: id {@code copyId}, {@code
   * parent_transaction} = the parent, reference {@code <ref>_q}, and its own copy of the metadata.
   */
  public static PreparedTransaction of(PreparedTransaction parent, String copyId) {
    return withIdentity(
        parent,
        copyId,
        parent.transactionId(),
        parent.reference() + REFERENCE_SUFFIX,
        new LinkedHashMap<>(parent.metaData()));
  }

  /**
   * The queue copy as the worker stores it (03 §2, Jblink {@code transaction_execution.go:199}):
   * {@link #of} with the parent's status mapped by {@link #workerStatus}.
   */
  public static PreparedTransaction applied(PreparedTransaction parent, String copyId) {
    return withIdentity(
        parent,
        copyId,
        parent.transactionId(),
        parent.reference() + REFERENCE_SUFFIX,
        new LinkedHashMap<>(parent.metaData()),
        workerStatus(parent.status(), parent.inflight()));
  }

  /** {@code meta_data} key of a REJECTED copy's reason (03 §14, Jblink parity). */
  public static final String REJECTION_REASON = "jblink_rejection_reason";

  /**
   * The REJECTED queue copy (03 §14, Jblink {@code RejectTransaction}): {@link #of} with status
   * REJECTED and {@code meta_data.jblink_rejection_reason = reason}.
   */
  public static PreparedTransaction rejected(
      PreparedTransaction parent, String copyId, String reason) {
    Map<String, Object> metaData = new LinkedHashMap<>(parent.metaData());
    metaData.put(REJECTION_REASON, reason);
    return withIdentity(
        parent,
        copyId,
        parent.transactionId(),
        parent.reference() + REFERENCE_SUFFIX,
        metaData,
        TransactionStatus.REJECTED);
  }

  /**
   * 03 §2: QUEUED, SCHEDULED and APPLIED become APPLIED, VOID stays VOID, and any of them becomes
   * INFLIGHT when the inflight flag is set.
   *
   * @throws IllegalArgumentException for a status the worker never applies (INFLIGHT, REJECTED)
   */
  public static TransactionStatus workerStatus(TransactionStatus status, boolean inflight) {
    TransactionStatus mapped =
        switch (status) {
          case QUEUED, SCHEDULED, APPLIED -> TransactionStatus.APPLIED;
          case VOID -> TransactionStatus.VOID;
          case INFLIGHT, REJECTED ->
              throw new IllegalArgumentException("a " + status + " transaction is not applied");
        };
    return inflight ? TransactionStatus.INFLIGHT : mapped;
  }

  private static PreparedTransaction withIdentity(
      PreparedTransaction t,
      String transactionId,
      @Nullable String parentTransaction,
      String reference,
      Map<String, Object> metaData) {
    return withIdentity(t, transactionId, parentTransaction, reference, metaData, t.status());
  }

  private static PreparedTransaction withIdentity(
      PreparedTransaction t,
      String transactionId,
      @Nullable String parentTransaction,
      String reference,
      Map<String, Object> metaData,
      TransactionStatus status) {
    return new PreparedTransaction(
        transactionId,
        parentTransaction,
        reference,
        t.amount(),
        t.preciseAmount(),
        t.precision(),
        t.currency(),
        t.description(),
        t.source(),
        t.destination(),
        t.allowOverdraft(),
        t.overdraftLimit(),
        t.inflight(),
        t.atomic(),
        t.skipQueue(),
        status,
        t.hash(),
        t.createdAt(),
        t.effectiveDate(),
        t.scheduledFor(),
        t.inflightExpiryDate(),
        t.inflightCommitDate(),
        metaData);
  }
}
