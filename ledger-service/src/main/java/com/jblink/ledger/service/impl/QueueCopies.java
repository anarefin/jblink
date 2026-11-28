package com.jblink.ledger.service.impl;

import java.util.LinkedHashMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * The rows of the queued path (03 §1, §3 step 6; Blnk {@code createQueueCopy}, {@code
 * transaction_queue.go:435}).
 */
public final class QueueCopies {

  /** Set on the QUEUED parent to its own id (Blnk parity); the queue copy inherits it. */
  public static final String QUEUED_PARENT_TRANSACTION = "QUEUED_PARENT_TRANSACTION";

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

  private static PreparedTransaction withIdentity(
      PreparedTransaction t,
      String transactionId,
      @Nullable String parentTransaction,
      String reference,
      Map<String, Object> metaData) {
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
        t.status(),
        t.hash(),
        t.createdAt(),
        t.effectiveDate(),
        t.scheduledFor(),
        t.inflightExpiryDate(),
        t.inflightCommitDate(),
        metaData);
  }
}
