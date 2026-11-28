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
import java.security.MessageDigest;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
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

  /** A stored row with the fingerprint it was accepted with ({@code null} before D-13). */
  static final class Stored {
    private final Transaction transaction;
    private final byte @Nullable [] fingerprint;

    Stored(Transaction transaction, byte @Nullable [] fingerprint) {
      this.transaction = transaction;
      this.fingerprint = fingerprint == null ? null : fingerprint.clone();
    }

    Transaction transaction() {
      return transaction;
    }

    /** Whether the row was accepted with exactly {@code candidate}. */
    boolean matches(byte[] candidate) {
      return fingerprint != null && MessageDigest.isEqual(fingerprint, candidate);
    }
  }

  private final TransactionRepository transactions;
  private final BalanceRepository balances;
  private final OutboxEventRepository outbox;
  private final OutboxProperties outboxProperties;
  private final ApplicationEventPublisher events;

  public QueuedTransactionWriter(
      TransactionRepository transactions,
      BalanceRepository balances,
      OutboxEventRepository outbox,
      OutboxProperties outboxProperties,
      ApplicationEventPublisher events) {
    this.transactions = transactions;
    this.balances = balances;
    this.outbox = outbox;
    this.outboxProperties = outboxProperties;
    this.events = events;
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
            parent.source(),
            task.transactionId(),
            payload(task, parent.source()),
            outboxProperties.maxAttempts());
    events.publishEvent(new OutboxEventsWritten(List.of(eventId)));
    return TransactionRows.toModel(saved, false);
  }

  /** The stored row carrying {@code reference}, if any (the replay lookup, 03 §3.1). */
  @Transactional(readOnly = true)
  public Optional<Stored> findByReference(String reference) {
    return transactions
        .findByReference(reference)
        .map(e -> new Stored(TransactionRows.toModel(e, false), e.getRequestFingerprint()));
  }

  private BalanceEntity load(String balanceId) {
    return balances
        .findByBalanceId(balanceId)
        .orElseThrow(() ->
            new NotFoundException(
                ErrorCode.BAL_NOT_FOUND, "Balance with ID '%s' not found".formatted(balanceId)));
  }

  /** The task's fields, typed for JSON, plus the partition key. */
  static Map<String, Object> payload(TransactionTask task, String sourceBalanceId) {
    Map<String, Object> payload = new LinkedHashMap<>(task.toFields());
    payload.put(TransactionTask.ATTEMPT, task.attempt());
    payload.put(SOURCE_BALANCE_ID, sourceBalanceId);
    return payload;
  }
}
