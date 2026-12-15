package com.jblink.ledger.service.impl;

import com.jblink.ledger.common.enums.TransactionStatus;
import com.jblink.ledger.common.exception.ConflictException;
import com.jblink.ledger.common.exception.NotFoundException;
import com.jblink.ledger.service.QueueLaneResolver;
import com.jblink.ledger.service.domain.QueueLane;
import com.jblink.ledger.service.domain.ServerOwnedFlags;
import com.jblink.ledger.service.model.Transaction;
import com.jblink.ledger.service.model.TransactionTask;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

/**
 * The queued path's database transaction (03 §3 step 6, TE-1, CG-5): checks both balances exist and
 * match the transaction's currency and precision (D-1, D-15), then inserts the QUEUED parent and
 * its {@code ENQUEUE} outbox event together. Either both commit or neither does, and the event is
 * published for delivery only after the commit (04 §3.2). No balance is locked or written; the
 * worker (ticket 14) applies the transfer.
 *
 * <p>Before that transaction starts, the lane of each new QUEUED row is chosen by the {@link
 * QueueLaneResolver} (hot-accounts spec §3, §8), so the row never counts itself as pending and a
 * failed lane lookup can never abort the insert. The lane is saved as {@code meta_data.queue_lane}
 * on the parent (and on every split leg) and in the ENQUEUE payload, which the dispatcher routes on
 * without deciding again. SCHEDULED rows and refunds queued behind another transaction are always
 * {@code normal}: neither is ever hot-lane routed.
 */
@Service
public class QueuedTransactionWriter {

  private static final Logger log = LoggerFactory.getLogger(QueuedTransactionWriter.class);

  /** ENQUEUE events are ordered per source balance, the partition key (D-4). */
  static final String AGGREGATE_TYPE = "balance";

  static final String SOURCE_BALANCE_ID = "source_balance_id";

  /** Set on the ENQUEUE payload of a SCHEDULED task: when the task becomes due. */
  public static final String SCHEDULED_FOR = "scheduled_for";

  private final QueuedTransactionInserter inserter;
  private final QueueLaneResolver lanes;

  public QueuedTransactionWriter(
      QueuedTransactionInserter inserter, ObjectProvider<QueueLaneResolver> lanes) {
    this.inserter = inserter;
    this.lanes = lanes.getIfAvailable(() -> QueueLaneResolver.NORMAL_ONLY);
  }

  /**
   * Persists {@code parent} (balances resolved) with {@code fingerprint}, and the event that
   * enqueues {@code task}.
   *
   * @throws NotFoundException {@code BAL_NOT_FOUND}
   * @throws com.jblink.ledger.common.exception.ValidationException a currency or precision mismatch
   * @throws ConflictException {@code TXN_DUPLICATE_REFERENCE} when the reference won a race
   */
  public Transaction persist(PreparedTransaction parent, byte[] fingerprint, TransactionTask task) {
    PreparedTransaction laned = withLane(parent, laneOf(parent));
    return inserter.insertOne(laned, fingerprint, task, laned.source());
  }

  /**
   * {@link #persist} without a fingerprint, ordered and partitioned by {@code partitionBalanceId}
   * instead of the row's own source: the refund of a still-QUEUED transaction goes onto that
   * transaction's partition, behind it (03 §8, CG-4; ticket 22).
   */
  public Transaction persistBehind(
      PreparedTransaction parent, TransactionTask task, String partitionBalanceId) {
    PreparedTransaction laned = withLane(parent, QueueLane.NORMAL);
    return inserter.insertOne(laned, null, task, partitionBalanceId);
  }

  /**
   * The legs of a queued split (03 §3 step 7), each with its own enqueue event, all in this one
   * database transaction: either every leg is queued or none is. {@code tasks.get(i)} enqueues
   * {@code legs.get(i)}; legs carry no fingerprint (03 §3.1).
   *
   * @throws ConflictException {@code TXN_DUPLICATE_REFERENCE} when a leg's reference is taken
   */
  public List<Transaction> persistLegs(
      List<PreparedTransaction> legs, List<TransactionTask> tasks) {
    if (legs.size() != tasks.size()) {
      throw new IllegalArgumentException("one task per leg");
    }
    // Every leg's lane is chosen before any leg is inserted: none counts another as pending.
    List<PreparedTransaction> laned = new ArrayList<>(legs.size());
    for (PreparedTransaction leg : legs) {
      laned.add(withLane(leg, laneOf(leg)));
    }
    return inserter.insertLegs(laned, tasks);
  }

  /**
   * The lane of a new row (hot-accounts spec §8): a QUEUED transfer asks the resolver, anything
   * else (SCHEDULED) is normal. Never fails: an error of the resolver gives the normal lane.
   */
  private QueueLane laneOf(PreparedTransaction row) {
    if (row.status() != TransactionStatus.QUEUED) {
      return QueueLane.NORMAL;
    }
    try {
      return lanes.resolve(row.source(), row.destination(), row.currency());
    } catch (RuntimeException e) {
      log.warn("queue lane lookup failed, using the normal lane: {}", e.getClass().getSimpleName());
      return QueueLane.NORMAL;
    }
  }

  /** {@code row} with {@code meta_data.queue_lane = lane}. */
  static PreparedTransaction withLane(PreparedTransaction row, QueueLane lane) {
    Map<String, Object> metaData = new LinkedHashMap<>(row.metaData());
    metaData.put(ServerOwnedFlags.QUEUE_LANE, lane.stored());
    return new PreparedTransaction(
        row.transactionId(),
        row.parentTransaction(),
        row.reference(),
        row.amount(),
        row.preciseAmount(),
        row.precision(),
        row.currency(),
        row.description(),
        row.source(),
        row.destination(),
        row.allowOverdraft(),
        row.overdraftLimit(),
        row.inflight(),
        row.atomic(),
        row.skipQueue(),
        row.status(),
        row.hash(),
        row.createdAt(),
        row.effectiveDate(),
        row.scheduledFor(),
        row.inflightExpiryDate(),
        row.inflightCommitDate(),
        metaData);
  }

  /** Set on the ENQUEUE payload: the rest of the pair the hot-pair lane routes by (ticket 19). */
  public static final String DESTINATION_BALANCE_ID = "destination_balance_id";

  public static final String CURRENCY = "currency";

  /** Set on every ENQUEUE payload: the lane saved on the row, {@code normal} or {@code hot}. */
  public static final String QUEUE_LANE = ServerOwnedFlags.QUEUE_LANE;

  /** The task's fields, typed for JSON, plus the partition key. */
  static Map<String, Object> payload(TransactionTask task, String sourceBalanceId) {
    Map<String, Object> payload = new LinkedHashMap<>(task.toFields());
    payload.put(TransactionTask.ATTEMPT, task.attempt());
    payload.put(SOURCE_BALANCE_ID, sourceBalanceId);
    return payload;
  }

  /**
   * {@link #payload(TransactionTask, String)} plus, for a SCHEDULED parent, {@code scheduled_for}
   * (RFC 3339 UTC): the relay then delays the task until that time (04 §5; ticket 18).
   */
  static Map<String, Object> payload(
      TransactionTask task, String sourceBalanceId, @Nullable Instant scheduledFor) {
    Map<String, Object> payload = payload(task, sourceBalanceId);
    if (scheduledFor != null) {
      payload.put(SCHEDULED_FOR, scheduledFor.toString());
    }
    return payload;
  }
}
