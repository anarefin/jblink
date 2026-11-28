package com.jblink.ledger.service.impl;

import com.jblink.ledger.common.exception.ConflictException;
import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.NotFoundException;
import com.jblink.ledger.persistence.entity.BalanceEntity;
import com.jblink.ledger.persistence.entity.TransactionEntity;
import com.jblink.ledger.persistence.repository.BalanceRepository;
import com.jblink.ledger.persistence.repository.OutboxEventRepository;
import com.jblink.ledger.persistence.repository.TransactionRepository;
import com.jblink.ledger.service.config.OutboxProperties;
import com.jblink.ledger.service.model.Transaction;
import com.jblink.ledger.service.model.TransactionTask;
import com.jblink.ledger.service.outbox.OutboxEventType;
import com.jblink.ledger.service.outbox.OutboxEventsWritten;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The queued path's database transaction (03 §3 step 6, TE-1, CG-5): checks both balances exist and
 * match the transaction's currency and precision (D-1, D-15), then inserts the QUEUED parent and
 * its {@code ENQUEUE} outbox event together. Either both commit or neither does, and the event is
 * published for delivery only after the commit (04 §3.2). No balance is locked or written; the
 * worker (ticket 14) applies the transfer.
 */
@Service
@Transactional
public class QueuedTransactionWriter {

  /** ENQUEUE events are ordered per source balance, the partition key (D-4). */
  static final String AGGREGATE_TYPE = "balance";

  static final String SOURCE_BALANCE_ID = "source_balance_id";

  /** Set on the ENQUEUE payload of a SCHEDULED task: when the task becomes due. */
  public static final String SCHEDULED_FOR = "scheduled_for";

  private final TransactionRepository transactions;
  private final BalanceRepository balances;
  private final OutboxEventRepository outbox;
  private final OutboxProperties outboxProperties;
  private final ApplicationEventPublisher events;
  private final SearchIndexEvents searchIndex;
  private final LedgerEvents ledgerEvents;

  public QueuedTransactionWriter(
      TransactionRepository transactions,
      BalanceRepository balances,
      OutboxEventRepository outbox,
      OutboxProperties outboxProperties,
      ApplicationEventPublisher events,
      SearchIndexEvents searchIndex,
      LedgerEvents ledgerEvents) {
    this.ledgerEvents = ledgerEvents;
    this.transactions = transactions;
    this.balances = balances;
    this.outbox = outbox;
    this.outboxProperties = outboxProperties;
    this.events = events;
    this.searchIndex = searchIndex;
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
    Written written = insert(parent, fingerprint, task, parent.source());
    events.publishEvent(new OutboxEventsWritten(List.of(written.eventId())));
    return written.row();
  }

  /**
   * {@link #persist} without a fingerprint, ordered and partitioned by {@code partitionBalanceId}
   * instead of the row's own source: the refund of a still-QUEUED transaction goes onto that
   * transaction's partition, behind it (03 §8, CG-4; ticket 22).
   */
  public Transaction persistBehind(
      PreparedTransaction parent, TransactionTask task, String partitionBalanceId) {
    Written written = insert(parent, null, task, partitionBalanceId);
    events.publishEvent(new OutboxEventsWritten(List.of(written.eventId())));
    return written.row();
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
    List<Transaction> rows = new ArrayList<>();
    List<Long> eventIds = new ArrayList<>();
    for (int i = 0; i < legs.size(); i++) {
      Written written = insert(legs.get(i), null, tasks.get(i), legs.get(i).source());
      rows.add(written.row());
      eventIds.add(written.eventId());
    }
    events.publishEvent(new OutboxEventsWritten(eventIds));
    return rows;
  }

  private record Written(Transaction row, long eventId) {}

  private Written insert(
      PreparedTransaction parent,
      byte @Nullable [] fingerprint,
      TransactionTask task,
      String partitionBalanceId) {
    TransactionWriter.checkCurrencyAndPrecision(parent, load(parent.source()));
    TransactionWriter.checkCurrencyAndPrecision(parent, load(parent.destination()));

    TransactionEntity row = TransactionRows.toEntity(parent);
    row.setRequestFingerprint(fingerprint);
    TransactionEntity saved;
    try {
      saved = transactions.saveAndFlush(row);
    } catch (DataIntegrityViolationException e) {
      if (Constraints.violates(e, TransactionWriter.UQ_TXN_REFERENCE)) {
        throw new ConflictException(
            ErrorCode.TXN_DUPLICATE_REFERENCE,
            "reference %s has already been used".formatted(parent.reference()),
            null,
            e);
      }
      throw e;
    }

    long eventId =
        outbox.insert(
            OutboxEventType.ENQUEUE.name(),
            AGGREGATE_TYPE,
            partitionBalanceId,
            task.transactionId(),
            withPair(payload(task, partitionBalanceId, parent.scheduledFor()), parent),
            outboxProperties.maxAttempts());
    searchIndex.transactionWritten(parent.transactionId(), parent.source(), parent.destination());
    // Ticket 26: transaction.queued / .scheduled, after the ENQUEUE event of the same commit.
    ledgerEvents.transaction(parent);
    return new Written(TransactionRows.toModel(saved, false), eventId);
  }

  private BalanceEntity load(String balanceId) {
    return balances
        .findByBalanceId(balanceId)
        .orElseThrow(() ->
            new NotFoundException(
                ErrorCode.BAL_NOT_FOUND, "Balance with ID '%s' not found".formatted(balanceId)));
  }

  /** Set on the ENQUEUE payload: the rest of the pair the hot-pair lane routes by (ticket 19). */
  public static final String DESTINATION_BALANCE_ID = "destination_balance_id";

  public static final String CURRENCY = "currency";

  private static Map<String, Object> withPair(
      Map<String, Object> payload, PreparedTransaction parent) {
    if (!parent.source().equals(payload.get(SOURCE_BALANCE_ID))) {
      return payload; // partitioned by another balance (a refund): never hot-lane routed
    }
    payload.put(DESTINATION_BALANCE_ID, parent.destination());
    payload.put(CURRENCY, parent.currency());
    return payload;
  }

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
