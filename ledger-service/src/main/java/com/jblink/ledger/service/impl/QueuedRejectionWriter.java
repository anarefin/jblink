package com.jblink.ledger.service.impl;

import com.jblink.ledger.common.enums.TransactionStatus;
import com.jblink.ledger.common.exception.ConflictException;
import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.persistence.entity.TransactionEntity;
import com.jblink.ledger.persistence.repository.OutboxEventRepository;
import com.jblink.ledger.persistence.repository.TransactionRepository;
import com.jblink.ledger.service.config.OutboxProperties;
import com.jblink.ledger.service.model.RejectionOutcome;
import com.jblink.ledger.service.model.TransactionTask;
import com.jblink.ledger.service.outbox.OutboxEventType;
import com.jblink.ledger.service.outbox.OutboxEventsWritten;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The rejection's database transaction (03 §14, 04 §3.4): the REJECTED queue copy and its {@code
 * WEBHOOK transaction.rejected} outbox event commit together or not at all. Balances are not
 * touched. The event's aggregate is the transaction, not the source balance, so an event no
 * dispatcher delivers yet (ticket 26) never holds back the partition's ENQUEUE events (04 §8).
 */
@Service
@Transactional
public class QueuedRejectionWriter {

  static final String AGGREGATE_TYPE = "transaction";

  /** The webhook event name (08 §1). */
  public static final String EVENT = "transaction.rejected";

  private final TransactionRepository transactions;
  private final OutboxEventRepository outbox;
  private final OutboxProperties outboxProperties;
  private final ApplicationEventPublisher events;
  private final LedgerEvents ledgerEvents;
  private final SearchIndexEvents searchIndex;

  public QueuedRejectionWriter(
      TransactionRepository transactions,
      OutboxEventRepository outbox,
      OutboxProperties outboxProperties,
      ApplicationEventPublisher events,
      LedgerEvents ledgerEvents,
      SearchIndexEvents searchIndex) {
    this.ledgerEvents = ledgerEvents;
    this.transactions = transactions;
    this.outbox = outbox;
    this.outboxProperties = outboxProperties;
    this.events = events;
    this.searchIndex = searchIndex;
  }

  /**
   * Rejects {@code task}'s parent in the bound tenant.
   *
   * @throws ConflictException {@code TXN_DUPLICATE_REFERENCE} when the copy's reference is taken
   */
  public RejectionOutcome reject(TransactionTask task, String reason) {
    Optional<TransactionEntity> stored =
        transactions.findByTransactionId(task.parentTransactionId());
    if (stored.isEmpty()) {
      return RejectionOutcome.notRejectable();
    }
    if (transactions.existsByParentTransactionAndStatusIn(
        task.parentTransactionId(), QueuedTaskReader.TERMINAL)) {
      return RejectionOutcome.alreadyProcessed();
    }
    PreparedTransaction parent = TransactionRows.toPrepared(stored.get());
    if (parent.status() != TransactionStatus.QUEUED
        && parent.status() != TransactionStatus.SCHEDULED) {
      return RejectionOutcome.notRejectable();
    }
    PreparedTransaction copy = QueueCopies.rejected(parent, task.transactionId(), reason);
    TransactionEntity saved;
    try {
      saved = transactions.saveAndFlush(TransactionRows.toEntity(copy));
    } catch (DataIntegrityViolationException e) {
      if (Constraints.violates(e, TransactionWriter.UQ_TXN_REFERENCE)) {
        throw new ConflictException(
            ErrorCode.TXN_DUPLICATE_REFERENCE,
            "reference %s has already been used".formatted(copy.reference()),
            null,
            e);
      }
      throw e;
    }
    Map<String, Object> payload = new LinkedHashMap<>();
    payload.put("event", EVENT);
    payload.put("transaction_id", copy.transactionId());
    payload.put("parent_transaction_id", parent.transactionId());
    long eventId =
        outbox.insert(
            OutboxEventType.WEBHOOK.name(),
            AGGREGATE_TYPE,
            copy.transactionId(),
            EVENT + ":" + copy.transactionId(),
            payload,
            outboxProperties.maxAttempts());
    events.publishEvent(new OutboxEventsWritten(List.of(eventId)));
    // Ticket 27: Jblink runs post-transaction hooks on a rejection too (transaction_rejection.go).
    ledgerEvents.postTransactionHooks(List.of(copy));
    searchIndex.transactionWritten(copy.transactionId(), copy.source(), copy.destination());
    return RejectionOutcome.rejected(TransactionRows.toModel(saved, false));
  }
}
