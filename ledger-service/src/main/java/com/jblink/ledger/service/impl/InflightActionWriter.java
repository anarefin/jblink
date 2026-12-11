package com.jblink.ledger.service.impl;

import com.jblink.ledger.common.enums.TransactionStatus;
import com.jblink.ledger.common.exception.ConflictException;
import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.NotFoundException;
import com.jblink.ledger.common.exception.ValidationException;
import com.jblink.ledger.common.util.IdGenerator;
import com.jblink.ledger.common.util.Money;
import com.jblink.ledger.persistence.entity.BalanceEntity;
import com.jblink.ledger.persistence.entity.TransactionEntity;
import com.jblink.ledger.persistence.repository.BalanceRepository;
import com.jblink.ledger.persistence.repository.BalanceWriteRepository;
import com.jblink.ledger.persistence.repository.InflightRepository;
import com.jblink.ledger.persistence.repository.OutboxEventRepository;
import com.jblink.ledger.persistence.repository.TransactionRepository;
import com.jblink.ledger.service.config.OutboxProperties;
import com.jblink.ledger.service.domain.BalanceAmounts;
import com.jblink.ledger.service.domain.BalanceSnapshot;
import com.jblink.ledger.service.domain.InflightSettlement;
import com.jblink.ledger.service.domain.ServerOwnedFlags;
import com.jblink.ledger.service.domain.TransactionHash;
import com.jblink.ledger.service.model.InflightAction;
import com.jblink.ledger.service.model.Transaction;
import com.jblink.ledger.service.outbox.OutboxEventType;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * One commit or void of one inflight leg as one database transaction, run while the caller holds
 * the leg's action lock and both balance locks (IF-3, IF-4, IF-5, CG-1). Inside it re-checks
 * everything the request was validated against: an earlier child under the same reference
 * (replayed, IF-8), the leg still INFLIGHT and not voided, and the remainder; then moves the
 * amounts with the version-checked update, inserts the APPLIED or VOID child, and writes its {@code
 * WEBHOOK} and {@code MONITOR_EVAL} outbox rows (delivered by tickets 26 and 28).
 */
@Service
@Transactional
public class InflightActionWriter {

  static final String AGGREGATE_TRANSACTION = "transaction";

  /** What {@link #settle} wrote, or found already written ({@code replayed}). */
  public record Settled(Transaction child, boolean replayed) {}

  private final TransactionRepository transactions;
  private final InflightRepository inflight;
  private final BalanceRepository balances;
  private final BalanceWriteRepository balanceWrites;
  private final OutboxEventRepository outbox;
  private final OutboxProperties outboxProperties;
  private final IdGenerator ids;
  private final Clock clock;
  private final SearchIndexEvents searchIndex;
  private final LedgerEvents ledgerEvents;
  private final HotBalanceWriter hotBalances;

  public InflightActionWriter(
      TransactionRepository transactions,
      InflightRepository inflight,
      BalanceRepository balances,
      BalanceWriteRepository balanceWrites,
      OutboxEventRepository outbox,
      OutboxProperties outboxProperties,
      IdGenerator ids,
      Clock clock,
      SearchIndexEvents searchIndex,
      LedgerEvents ledgerEvents,
      HotBalanceWriter hotBalances) {
    this.hotBalances = hotBalances;
    this.ledgerEvents = ledgerEvents;
    this.transactions = transactions;
    this.inflight = inflight;
    this.balances = balances;
    this.balanceWrites = balanceWrites;
    this.outbox = outbox;
    this.outboxProperties = outboxProperties;
    this.ids = ids;
    this.clock = clock;
    this.searchIndex = searchIndex;
  }

  /** 03 §1: a commit is stored APPLIED, a void VOID. */
  static TransactionStatus childStatus(InflightAction action) {
    return action == InflightAction.COMMIT ? TransactionStatus.APPLIED : TransactionStatus.VOID;
  }

  /**
   * Settles {@code leg}.
   *
   * @param requested the commit amount in minor units, {@code null} for the full remainder
   * @param childReference the child's reference ({@link
   *     com.jblink.ledger.service.domain.InflightKeys#childReference}); {@code null} for a fresh
   *     {@code ref_} id
   * @throws ConflictException {@code TXN_DUPLICATE_REFERENCE} when the reference is taken by
   *     another action, or was taken concurrently (the caller re-reads it), {@code
   *     TXN_ALREADY_VOIDED}, {@code TXN_ALREADY_COMMITTED}, {@code GEN_CONFLICT}
   */
  public Settled settle(
      PreparedTransaction leg,
      InflightAction action,
      @Nullable BigInteger requested,
      @Nullable String childReference,
      boolean skipQueue) {
    if (childReference != null) {
      var earlier = transactions.findByReference(childReference);
      if (earlier.isPresent()) {
        return new Settled(
            InflightLegs.answer(
                earlier.get(), childReference, leg.transactionId(), action, requested),
            true);
      }
    }
    TransactionEntity stored =
        transactions
            .findByTransactionId(leg.transactionId())
            .orElseThrow(() ->
                new NotFoundException(
                    ErrorCode.TXN_NOT_FOUND,
                    "transaction %s not found".formatted(leg.transactionId())));
    if (stored.getStatus() != TransactionStatus.INFLIGHT) {
      throw new ValidationException(ErrorCode.TXN_NOT_INFLIGHT, InflightSettlement.NOT_INFLIGHT);
    }
    boolean voided = inflight.voided(leg.transactionId());
    BigInteger remaining =
        voided
            ? BigInteger.ZERO
            : InflightSettlement.remaining(
                stored.getPreciseAmount(), inflight.committed(leg.transactionId()));
    BigInteger x =
        InflightSettlement.settleAmount(
            action == InflightAction.COMMIT,
            voided,
            stored.getPreciseAmount(),
            remaining,
            requested,
            leg.currency(),
            leg.precision());

    BalanceEntity source = load(leg.source());
    BalanceEntity destination = load(leg.destination());
    BalanceAmounts src = amounts(source);
    BalanceAmounts dst = amounts(destination);
    if (action == InflightAction.COMMIT) {
      src = InflightSettlement.commitDebit(src, x);
      dst = InflightSettlement.commitCredit(dst, x);
    } else {
      src = InflightSettlement.releaseDebit(src, x);
      dst = InflightSettlement.releaseCredit(dst, x);
    }
    // Rows are written in lock order, as TransactionWriter does.
    List<Write> writes = List.of(new Write(source, src), new Write(destination, dst));
    writes.stream()
        .sorted(Comparator.comparing(w -> w.balance().getBalanceId()))
        .forEach(w -> update(w, leg.transactionId()));

    PreparedTransaction child =
        child(leg, action, x, childReference == null ? ids.next("ref") : childReference);
    TransactionEntity saved;
    try {
      saved = transactions.saveAndFlush(TransactionRows.toEntity(child));
    } catch (DataIntegrityViolationException e) {
      if (Constraints.violates(e, TransactionWriter.UQ_TXN_REFERENCE)) {
        throw new ConflictException(
            ErrorCode.TXN_DUPLICATE_REFERENCE,
            "reference %s has already been used".formatted(child.reference()),
            null,
            e);
      }
      throw e;
    }
    events(child, action);
    searchIndex.transactionWritten(child.transactionId(), child.source(), child.destination());
    // Ticket 28: each balance's monitors are evaluated as of this write (version bumped by update).
    ledgerEvents.monitorEvaluations(
        child.transactionId(),
        writes.stream()
            .map(w ->
                BalanceSnapshot.of(
                    w.balance().getBalanceId(), w.balance().getVersion() + 1, w.amounts()))
            .toList());
    // Ticket 27: the commit's or void's POST_TRANSACTION hook rows commit with it.
    ledgerEvents.postTransactionHooks(List.of(child));
    // Ticket 38: the leg's lineage shadows follow this commit or void (08 §6).
    ledgerEvents.shadowWork(
        leg,
        child,
        action == InflightAction.COMMIT,
        x,
        action == InflightAction.VOID || remaining.subtract(x).signum() <= 0,
        source,
        destination);
    return new Settled(TransactionRows.toModel(saved, skipQueue), false);
  }

  /**
   * Jblink {@code finalizeCommitment} / {@code finalizeVoidTransaction}: a copy of the leg with a
   * new id, {@code parent_transaction} = the leg, the settled amount, the inflight flag off (D-9)
   * and a fresh hash and creation time.
   */
  private PreparedTransaction child(
      PreparedTransaction leg, InflightAction action, BigInteger x, String reference) {
    BigDecimal amount = Money.amount(x, leg.precision());
    Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
    Map<String, Object> metaData = new LinkedHashMap<>(leg.metaData());
    metaData.remove(ServerOwnedFlags.INFLIGHT);
    return new PreparedTransaction(
        ids.next("txn"),
        leg.transactionId(),
        reference,
        amount,
        x,
        leg.precision(),
        leg.currency(),
        leg.description(),
        leg.source(),
        leg.destination(),
        leg.allowOverdraft(),
        leg.overdraftLimit(),
        false,
        leg.atomic(),
        leg.skipQueue(),
        childStatus(action),
        TransactionHash.of(amount, reference, leg.currency(), leg.source(), leg.destination()),
        now,
        leg.effectiveDate(),
        leg.scheduledFor(),
        leg.inflightExpiryDate(),
        leg.inflightCommitDate(),
        metaData);
  }

  /**
   * {@code transaction.applied} / {@code transaction.void}; the monitor runs are written by {@link
   * LedgerEvents#monitorEvaluations} (ticket 28).
   */
  private void events(PreparedTransaction child, InflightAction action) {
    String event = action == InflightAction.COMMIT ? "transaction.applied" : "transaction.void";
    Map<String, Object> webhook = new LinkedHashMap<>();
    webhook.put("event", event);
    webhook.put("transaction_id", child.transactionId());
    // Ordered per hold, so a hold's commits and void are delivered in the order they happened.
    outbox.insert(
        OutboxEventType.WEBHOOK.name(),
        AGGREGATE_TRANSACTION,
        child.parentTransaction() == null ? child.transactionId() : child.parentTransaction(),
        child.transactionId(),
        webhook,
        outboxProperties.maxAttempts());
  }

  private record Write(BalanceEntity balance, BalanceAmounts amounts) {}

  private void update(Write w, String routingId) {
    BalanceEntity b = w.balance();
    int rows;
    try {
      if (HotBalanceWriter.isHot(b)) {
        // Jledger 14 (D-114): the hold's amounts are moved on whichever shards hold them.
        hotBalances.write(b, amounts(b), w.amounts(), routingId, null);
        return;
      }
      // A commit or void never lowers available, so no floor is declared (D-107): the database
      // refuses one that would, and that surfaces as insufficient funds rather than a 500.
      rows =
          balanceWrites.updateAmounts(
              b.getBalanceId(),
              b.getVersion(),
              w.amounts().creditBalance(),
              w.amounts().debitBalance(),
              w.amounts().inflightCreditBalance(),
              w.amounts().inflightDebitBalance(),
              null);
    } catch (DataIntegrityViolationException e) {
      if (Constraints.violates(e, TransactionWriter.BAL_AVAILABLE_FLOOR)) {
        throw com.jblink.ledger.service.domain.FundsCheck.floorViolated(BigInteger.ZERO);
      }
      throw e;
    }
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

  private static BalanceAmounts amounts(BalanceEntity b) {
    return new BalanceAmounts(
        b.getCreditBalance(),
        b.getDebitBalance(),
        b.getInflightCreditBalance(),
        b.getInflightDebitBalance());
  }
}
