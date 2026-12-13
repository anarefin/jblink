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
import com.jblink.ledger.service.domain.QueueLane;
import com.jblink.ledger.service.model.Transaction;
import com.jblink.ledger.service.model.TransactionTask;
import com.jblink.ledger.service.outbox.OutboxEventType;
import com.jblink.ledger.service.outbox.OutboxEventsWritten;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The database transaction of the queued path (03 §3 step 6, TE-1, CG-5), used by {@link
 * QueuedTransactionWriter} once it has chosen each row's lane. It checks that both balances exist
 * and match the transaction's currency and precision (D-1, D-15). It then inserts each QUEUED row
 * together with its {@code ENQUEUE} outbox event: either both commit or neither does, and the
 * events are published for delivery only after the commit (04 §3.2).
 */
@Service
@Transactional
class QueuedTransactionInserter {

  private final TransactionRepository transactions;
  private final BalanceRepository balances;
  private final OutboxEventRepository outbox;
  private final OutboxProperties outboxProperties;
  private final ApplicationEventPublisher events;
  private final LedgerEvents ledgerEvents;

  QueuedTransactionInserter(
      TransactionRepository transactions,
      BalanceRepository balances,
      OutboxEventRepository outbox,
      OutboxProperties outboxProperties,
      ApplicationEventPublisher events,
      LedgerEvents ledgerEvents) {
    this.transactions = transactions;
    this.balances = balances;
    this.outbox = outbox;
    this.outboxProperties = outboxProperties;
    this.events = events;
    this.ledgerEvents = ledgerEvents;
  }

  /** One row (lane already in its {@code meta_data}) and its ENQUEUE event, in one transaction. */
  public Transaction insertOne(
      PreparedTransaction row,
      byte @Nullable [] fingerprint,
      TransactionTask task,
      String partitionBalanceId) {
    Written written = insert(row, fingerprint, task, partitionBalanceId);
    events.publishEvent(new OutboxEventsWritten(List.of(written.eventId())));
    return written.row();
  }

  /** Every leg and its ENQUEUE event, all in this one transaction: all are queued or none. */
  public List<Transaction> insertLegs(List<PreparedTransaction> legs, List<TransactionTask> tasks) {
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
            QueuedTransactionWriter.AGGREGATE_TYPE,
            partitionBalanceId,
            task.transactionId(),
            withLane(
                withPair(
                    QueuedTransactionWriter.payload(
                        task, partitionBalanceId, parent.scheduledFor()),
                    parent),
                parent),
            outboxProperties.maxAttempts());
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

  private static Map<String, Object> withLane(
      Map<String, Object> payload, PreparedTransaction parent) {
    payload.put(QueuedTransactionWriter.QUEUE_LANE, QueueLane.of(parent.metaData()).stored());
    return payload;
  }

  private static Map<String, Object> withPair(
      Map<String, Object> payload, PreparedTransaction parent) {
    if (!parent.source().equals(payload.get(QueuedTransactionWriter.SOURCE_BALANCE_ID))) {
      return payload; // partitioned by another balance (a refund): never hot-lane routed
    }
    payload.put(QueuedTransactionWriter.DESTINATION_BALANCE_ID, parent.destination());
    payload.put(QueuedTransactionWriter.CURRENCY, parent.currency());
    return payload;
  }
}
