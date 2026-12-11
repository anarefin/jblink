package com.jblink.ledger.service.impl;

import com.jblink.ledger.common.exception.ConflictException;
import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.NotFoundException;
import com.jblink.ledger.persistence.entity.BalanceEntity;
import com.jblink.ledger.persistence.entity.TransactionEntity;
import com.jblink.ledger.persistence.repository.BalanceRepository;
import com.jblink.ledger.persistence.repository.BalanceWriteRepository;
import com.jblink.ledger.persistence.repository.ProcessedMessageRepository;
import com.jblink.ledger.persistence.repository.TransactionRepository;
import com.jblink.ledger.service.domain.BalanceAmounts;
import com.jblink.ledger.service.domain.BalanceChecks;
import com.jblink.ledger.service.domain.BalanceSnapshot;
import com.jblink.ledger.service.domain.FundsCheck;
import com.jblink.ledger.service.model.Transaction;
import java.math.BigInteger;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 03 §4 steps 4-9, the part that runs inside the balance lock, as one database transaction (default
 * READ COMMITTED): check the reference, load both balances, check currency, precision and funds,
 * write both balances with their version check, and insert the row. {@link TransactionApplier}
 * holds the lock around this bean, so the commit happens before the lock is released. A reference
 * already used is refused as {@code TXN_DUPLICATE_REFERENCE}; {@link TransactionReplays} turns that
 * into a replay or a mismatch (ticket 09). The outbox tickets add their event rows here.
 *
 * <p>Postgres is the final guard (jledger 07, D-107): the source's floor is declared to the {@code
 * balances_guard_floor} trigger before the write, and a refusal surfaces as the funds check's own
 * {@code TXN_INSUFFICIENT_FUNDS}. On the worker path the stream message's key (the QUEUED parent's
 * id) is recorded first, in this same database transaction, so a message already posted is refused
 * as already processed.
 */
@Service
@Transactional
public class TransactionWriter {

  static final String UQ_TXN_REFERENCE = "uq_txn_reference";
  static final String BAL_AVAILABLE_FLOOR = "bal_available_floor";

  private final TransactionRepository transactions;
  private final BalanceRepository balances;
  private final BalanceWriteRepository balanceWrites;
  private final QueuedDebits queuedDebits;
  private final InflightTimerRecorder inflightTimers;
  private final SearchIndexEvents searchIndex;
  private final LedgerEvents ledgerEvents;
  private final ProcessedMessageRepository processedMessages;
  private final HotBalanceWriter hotBalances;

  public TransactionWriter(
      TransactionRepository transactions,
      BalanceRepository balances,
      BalanceWriteRepository balanceWrites,
      QueuedDebits queuedDebits,
      InflightTimerRecorder inflightTimers,
      SearchIndexEvents searchIndex,
      LedgerEvents ledgerEvents,
      ProcessedMessageRepository processedMessages,
      HotBalanceWriter hotBalances) {
    this.hotBalances = hotBalances;
    this.ledgerEvents = ledgerEvents;
    this.processedMessages = processedMessages;
    this.transactions = transactions;
    this.balances = balances;
    this.balanceWrites = balanceWrites;
    this.queuedDebits = queuedDebits;
    this.inflightTimers = inflightTimers;
    this.searchIndex = searchIndex;
  }

  /** Applies {@code t} (source and destination already resolved to balance ids). */
  public Transaction write(PreparedTransaction t) {
    return write(t, null);
  }

  /**
   * {@link #write(PreparedTransaction)}, storing {@code requestFingerprint} on the row (03 §3.1).
   */
  public Transaction write(PreparedTransaction t, byte @Nullable [] requestFingerprint) {
    return write(t, requestFingerprint, TransactionApplier.Path.SYNC);
  }

  /**
   * {@link #write(PreparedTransaction, byte[])} on {@code path}, which decides whether the funds
   * check subtracts the source's queued debits (03 §6, D-14; {@link QueuedDebits}).
   */
  public Transaction write(
      PreparedTransaction t, byte @Nullable [] requestFingerprint, TransactionApplier.Path path) {
    if (transactions.existsByReference(t.reference())) {
      throw duplicateReference(t.reference(), null);
    }
    String messageKey = t.parentTransaction();
    if (path == TransactionApplier.Path.WORKER
        && messageKey != null
        && !processedMessages.record(messageKey, t.transactionId())) {
      throw new ConflictException(
          ErrorCode.TXN_DUPLICATE_REFERENCE,
          "stream message for %s has already been processed".formatted(messageKey));
    }
    BalanceEntity source = load(t.source());
    BalanceEntity destination = load(t.destination());
    checkCurrencyAndPrecision(t, source);
    checkCurrencyAndPrecision(t, destination);
    FundsCheck.check(
        source.getBalance(),
        source.getInflightDebitBalance(),
        queuedDebits.forFundsCheck(t, path),
        t.preciseAmount(),
        t.allowOverdraft(),
        t.overdraftLimit(),
        t.precision());

    BalanceAmounts debited = amounts(source).debit(t.preciseAmount(), t.inflight());
    BalanceAmounts credited = amounts(destination).credit(t.preciseAmount(), t.inflight());
    // D-107: the database refuses the debit below this floor even if the check above was wrong.
    @Nullable BigInteger floor =
        FundsCheck.floor(t.allowOverdraft(), t.overdraftLimit(), t.precision());
    Map<String, @Nullable BigInteger> floors = new HashMap<>();
    floors.put(source.getBalanceId(), floor);
    balanceWrites.declareFloors(floors);
    // Rows are written in the lock order, so even without the lock two writers cannot deadlock.
    try {
      List.of(new Write(source, debited), new Write(destination, credited)).stream()
          .sorted(Comparator.comparing(w -> w.balance().getBalanceId()))
          .forEach(w -> update(w, t.precision(), t.transactionId()));
    } catch (DataIntegrityViolationException e) {
      if (Constraints.violates(e, BAL_AVAILABLE_FLOOR)) {
        throw FundsCheck.floorViolated(floor);
      }
      throw e;
    }

    TransactionEntity saved;
    try {
      TransactionEntity row = TransactionRows.toEntity(t);
      row.setRequestFingerprint(requestFingerprint);
      saved = transactions.saveAndFlush(row);
    } catch (DataIntegrityViolationException e) {
      if (Constraints.violates(e, UQ_TXN_REFERENCE)) {
        throw duplicateReference(t.reference(), e);
      }
      throw e;
    }
    // Ticket 21: a hold's auto-void / auto-commit timers commit with it.
    inflightTimers.record(t);
    // Ticket 33: the row and both balances are re-indexed once this commits.
    searchIndex.transactionWritten(t.transactionId(), t.source(), t.destination());
    // Ticket 26: transaction.applied / .inflight commits with the row (D-2).
    ledgerEvents.transaction(t);
    // Ticket 37: the lineage work of a tracked balance commits with the row (08 §6, D-2).
    ledgerEvents.lineage(t, source, destination);
    // Ticket 28: each balance's monitors are evaluated as of this write (version bumped by update).
    ledgerEvents.monitorEvaluations(
        t.transactionId(),
        List.of(
            BalanceSnapshot.of(source.getBalanceId(), source.getVersion() + 1, debited),
            BalanceSnapshot.of(
                destination.getBalanceId(), destination.getVersion() + 1, credited)));
    return TransactionRows.toModel(saved, t.skipQueue());
  }

  private record Write(BalanceEntity balance, BalanceAmounts amounts) {}

  private void update(Write w, long precision, String transactionId) {
    BalanceEntity b = w.balance();
    if (HotBalanceWriter.isHot(b)) {
      // Jledger 14 (D-114): a hot balance is written to its shards, not its row.
      hotBalances.write(
          b, amounts(b), w.amounts(), transactionId, b.getPrecision() == null ? precision : null);
      return;
    }
    int rows =
        balanceWrites.updateAmounts(
            b.getBalanceId(),
            b.getVersion(),
            w.amounts().creditBalance(),
            w.amounts().debitBalance(),
            w.amounts().inflightCreditBalance(),
            w.amounts().inflightDebitBalance(),
            b.getPrecision() == null ? precision : null);
    if (rows == 0) {
      throw new ConflictException(
          ErrorCode.GEN_CONFLICT,
          "Optimistic locking failure: balance with ID '%s' may have been updated or deleted by"
                  .formatted(b.getBalanceId())
              + " another transaction");
    }
  }

  private BalanceEntity load(String balanceId) {
    return balances
        .findByBalanceId(balanceId)
        .orElseThrow(() ->
            new NotFoundException(
                ErrorCode.BAL_NOT_FOUND, "Balance with ID '%s' not found".formatted(balanceId)));
  }

  /** D-1 and D-15 (03 §4 step 6); also run when a queued transaction is accepted. */
  static void checkCurrencyAndPrecision(PreparedTransaction t, BalanceEntity balance) {
    BalanceChecks.currencyAndPrecision(
        t.currency(),
        t.precision(),
        balance.getBalanceId(),
        balance.getCurrency(),
        balance.getPrecision());
  }

  private static BalanceAmounts amounts(BalanceEntity b) {
    return new BalanceAmounts(
        b.getCreditBalance(),
        b.getDebitBalance(),
        b.getInflightCreditBalance(),
        b.getInflightDebitBalance());
  }

  private static ConflictException duplicateReference(
      String reference, @Nullable DataIntegrityViolationException cause) {
    return new ConflictException(
        ErrorCode.TXN_DUPLICATE_REFERENCE,
        "reference %s has already been used".formatted(reference),
        null,
        cause);
  }
}
