package com.jblink.ledger.service.impl;

import com.jblink.ledger.common.exception.ConflictException;
import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.NotFoundException;
import com.jblink.ledger.common.exception.ValidationException;
import com.jblink.ledger.common.util.IdGenerator;
import com.jblink.ledger.persistence.entity.BalanceEntity;
import com.jblink.ledger.persistence.entity.TransactionEntity;
import com.jblink.ledger.persistence.repository.BalanceWriteRepository;
import com.jblink.ledger.persistence.repository.CoalescingRepository;
import com.jblink.ledger.persistence.repository.OutboxEventRepository;
import com.jblink.ledger.persistence.repository.ProcessedMessageRepository;
import com.jblink.ledger.persistence.repository.TransactionRepository;
import com.jblink.ledger.service.SiblingFailurePolicy;
import com.jblink.ledger.service.config.CoalescingProperties;
import com.jblink.ledger.service.config.OutboxProperties;
import com.jblink.ledger.service.domain.BalanceAmounts;
import com.jblink.ledger.service.domain.BalanceSnapshot;
import com.jblink.ledger.service.domain.FundsCheck;
import com.jblink.ledger.service.model.Transaction;
import com.jblink.ledger.service.outbox.OutboxEventType;
import com.jblink.ledger.service.outbox.OutboxEventsWritten;
import java.math.BigInteger;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.jspecify.annotations.Nullable;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The coalesced batch's database transaction (04 §3.5 steps 3-5, 8; CG-1, CG-2, D-4), run by {@link
 * QueuedBatchApplier} while it holds the locks of every balance the batch touches:
 *
 * <ol>
 *   <li>re-checks the leader: a terminal child means another batch applied it;
 *   <li>keeps only siblings that are still pending and that are, per source, exactly the next
 *       pending rows of that source, so no transaction overtakes an earlier one of its source;
 *   <li>checks the references, in one prefetch query unless {@code disable-batch-reference-check};
 *   <li>applies the leader and then every sibling, in order, to the balances in memory, each with
 *       its own currency, precision and funds check (with ticket 16's queued debits, counting only
 *       what is still pending at that point); a sibling that fails is rejected on its own or left
 *       queued, as {@link SiblingFailurePolicy} decides, and a left one stops its source's later
 *       siblings;
 *   <li>writes every balance (version-checked, chunked), every queue copy and every rejection's
 *       outbox event, here, together.
 * </ol>
 *
 * A failure of the leader, or of the batch as such, throws and rolls everything back; the caller
 * then applies the leader alone.
 */
@Service
@Transactional
public class QueuedBatchWriter {

  /** The leader itself failed a check; the single path gives it its own outcome. */
  static final class LeaderFailed extends RuntimeException {
    private static final long serialVersionUID = 1L;

    LeaderFailed(RuntimeException cause) {
      super("leader failed in the batch: " + cause.getClass().getSimpleName(), cause);
    }
  }

  /** No sibling was left to apply with the leader. */
  static final class NothingToCoalesce extends RuntimeException {
    private static final long serialVersionUID = 1L;

    NothingToCoalesce() {
      super("no sibling left to coalesce", null, false, false);
    }
  }

  /**
   * What the batch committed.
   *
   * @param leaderCopy the leader's queue copy, or {@code null} when the leader was already applied
   * @param applied the siblings' APPLIED (or VOID) copies
   * @param rejected the siblings' REJECTED copies with their reason tags
   */
  public record Result(
      @Nullable Transaction leaderCopy,
      List<Transaction> applied,
      List<Map.Entry<Transaction, String>> rejected) {

    static Result leaderAlreadyApplied() {
      return new Result(null, List.of(), List.of());
    }

    public int size() {
      return 1 + applied.size() + rejected.size();
    }
  }

  private final TransactionRepository transactions;
  private final CoalescingRepository coalescing;
  private final OutboxEventRepository outbox;
  private final OutboxProperties outboxProperties;
  private final QueuedDebits queuedDebits;
  private final CoalescingProperties properties;
  private final IdGenerator ids;
  private final ApplicationEventPublisher events;
  private final InflightTimerRecorder inflightTimers;
  private final SearchIndexEvents searchIndex;
  private final LedgerEvents ledgerEvents;
  private final BalanceWriteRepository balanceWrites;
  private final ProcessedMessageRepository processedMessages;
  private final HotBalanceWriter hotBalances;

  public QueuedBatchWriter(
      TransactionRepository transactions,
      CoalescingRepository coalescing,
      OutboxEventRepository outbox,
      OutboxProperties outboxProperties,
      QueuedDebits queuedDebits,
      CoalescingProperties properties,
      IdGenerator ids,
      ApplicationEventPublisher events,
      InflightTimerRecorder inflightTimers,
      SearchIndexEvents searchIndex,
      LedgerEvents ledgerEvents,
      BalanceWriteRepository balanceWrites,
      ProcessedMessageRepository processedMessages,
      HotBalanceWriter hotBalances) {
    this.hotBalances = hotBalances;
    this.ledgerEvents = ledgerEvents;
    this.balanceWrites = balanceWrites;
    this.processedMessages = processedMessages;
    this.transactions = transactions;
    this.coalescing = coalescing;
    this.outbox = outbox;
    this.outboxProperties = outboxProperties;
    this.queuedDebits = queuedDebits;
    this.properties = properties;
    this.ids = ids;
    this.events = events;
    this.inflightTimers = inflightTimers;
    this.searchIndex = searchIndex;
  }

  /**
   * Applies {@code leader} (copy id {@code leaderCopyId}) and what it can of {@code siblings}.
   *
   * @throws LeaderFailed the leader failed a check
   * @throws NothingToCoalesce no sibling could join
   */
  public Result write(
      String tenantId,
      TransactionEntity leader,
      String leaderCopyId,
      List<TransactionEntity> siblings,
      SiblingFailurePolicy policy) {
    if (transactions.existsByParentTransactionAndStatusIn(
        leader.getTransactionId(), QueuedTaskReader.TERMINAL)) {
      return Result.leaderAlreadyApplied();
    }
    List<TransactionEntity> admitted = inOrder(leader, siblings);

    PreparedTransaction leaderCopy =
        QueueCopies.applied(TransactionRows.toPrepared(leader), leaderCopyId);
    Set<String> existing = existingReferences(leaderCopy, admitted);
    if (existing.contains(leaderCopy.reference())) {
      return Result.leaderAlreadyApplied();
    }
    admitted.removeIf(s -> existing.contains(s.getReference() + QueueCopies.REFERENCE_SUFFIX));
    if (admitted.isEmpty()) {
      throw new NothingToCoalesce();
    }

    Set<String> balanceIds = new HashSet<>();
    balanceIds.add(leaderCopy.source());
    balanceIds.add(leaderCopy.destination());
    for (TransactionEntity s : admitted) {
      balanceIds.add(Objects.requireNonNull(s.getSource()));
      balanceIds.add(Objects.requireNonNull(s.getDestination()));
    }
    Balances balances = new Balances(coalescing.balances(balanceIds), queuedDebits);

    List<PreparedTransaction> appliedCopies = new ArrayList<>();
    List<PreparedTransaction> rejectedCopies = new ArrayList<>();
    List<String> rejectedTags = new ArrayList<>();
    try {
      balances.apply(leaderCopy);
    } catch (RuntimeException e) {
      throw new LeaderFailed(e);
    }
    Set<String> stoppedSources = new HashSet<>();
    for (TransactionEntity sibling : admitted) {
      String source = Objects.requireNonNull(sibling.getSource());
      if (stoppedSources.contains(source)) {
        continue;
      }
      PreparedTransaction parent = TransactionRows.toPrepared(sibling);
      PreparedTransaction copy = QueueCopies.applied(parent, ids.next("txn"));
      try {
        balances.apply(copy);
        appliedCopies.add(copy);
      } catch (RuntimeException e) {
        SiblingFailurePolicy.Rejection rejection = policy.onSiblingFailure(tenantId, e);
        if (rejection == null) {
          stoppedSources.add(source);
          continue;
        }
        balances.settled(copy);
        rejectedCopies.add(QueueCopies.rejected(parent, copy.transactionId(), rejection.reason()));
        rejectedTags.add(rejection.reasonTag());
      }
    }
    if (appliedCopies.isEmpty() && rejectedCopies.isEmpty()) {
      throw new NothingToCoalesce();
    }

    // D-107: each copy's stream message key commits with the batch; a key already recorded
    // fails the batch, and the single path then reports that message as already processed.
    List<PreparedTransaction> keyed = new ArrayList<>();
    keyed.add(leaderCopy);
    keyed.addAll(appliedCopies);
    for (PreparedTransaction copy : keyed) {
      String key = Objects.requireNonNull(copy.parentTransaction());
      if (!processedMessages.record(key, copy.transactionId())) {
        throw new ConflictException(
            ErrorCode.TXN_DUPLICATE_REFERENCE,
            "stream message for %s has already been processed".formatted(key));
      }
    }

    List<CoalescingRepository.BalanceUpdate> updates = balances.updates();
    // D-107: the database floor per debited balance is the most permissive floor of its debits,
    // which the in-memory checks above already held every intermediate state to.
    balanceWrites.declareFloors(balances.floors());
    try {
      // Jledger 14 (D-114): hot balances go to their shards; the rest are version-checked rows.
      balances.writeHot(hotBalances, leaderCopy.transactionId());
      if (coalescing.updateBalances(updates).size() != updates.size()) {
        throw new ConflictException(
            ErrorCode.GEN_CONFLICT,
            "Optimistic locking failure: a balance of the coalesced batch was updated by another"
                + " transaction");
      }
    } catch (DataIntegrityViolationException e) {
      if (Constraints.violates(e, TransactionWriter.BAL_AVAILABLE_FLOOR)) {
        throw FundsCheck.floorViolated(BigInteger.ZERO);
      }
      throw e;
    }

    List<TransactionEntity> rows = new ArrayList<>();
    rows.add(TransactionRows.toEntity(leaderCopy));
    appliedCopies.forEach(c -> rows.add(TransactionRows.toEntity(c)));
    rejectedCopies.forEach(c -> rows.add(TransactionRows.toEntity(c)));
    List<TransactionEntity> saved = transactions.saveAllAndFlush(rows);
    // Ticket 21: every INFLIGHT copy's auto-void / auto-commit timers commit with the batch.
    inflightTimers.record(leaderCopy);
    appliedCopies.forEach(inflightTimers::record);
    // Ticket 33: every copy and its balances are re-indexed once the batch commits.
    for (TransactionEntity row : saved) {
      searchIndex.transactionWritten(row.getTransactionId(), row.getSource(), row.getDestination());
    }
    // Ticket 26: transaction.applied / .inflight of every copy the batch applied.
    List<PreparedTransaction> appliedRows = new ArrayList<>();
    appliedRows.add(leaderCopy);
    appliedRows.addAll(appliedCopies);
    ledgerEvents.transactions(appliedRows);
    // Ticket 37: the lineage work of every applied copy that touches a tracked balance (08 §6).
    for (PreparedTransaction row : appliedRows) {
      ledgerEvents.lineage(
          row, balances.balance(row.source()), balances.balance(row.destination()));
    }
    // Ticket 28: one monitor evaluation per balance the batch wrote, as of the batch's write.
    ledgerEvents.monitorEvaluations(
        null,
        updates.stream()
            .map(u ->
                BalanceSnapshot.of(
                    u.balanceId(),
                    u.version() + 1,
                    new BalanceAmounts(
                        u.creditBalance(),
                        u.debitBalance(),
                        u.inflightCreditBalance(),
                        u.inflightDebitBalance())))
            .toList());

    List<Long> eventIds = new ArrayList<>();
    for (PreparedTransaction copy : rejectedCopies) {
      eventIds.add(rejectionEvent(copy));
    }
    if (!eventIds.isEmpty()) {
      events.publishEvent(new OutboxEventsWritten(eventIds));
    }
    // Ticket 27: the rejected copies' POST_TRANSACTION hook rows (the applied ones came above).
    ledgerEvents.postTransactionHooks(rejectedCopies);

    Transaction leaderRow = TransactionRows.toModel(saved.get(0), false);
    List<Transaction> applied = new ArrayList<>();
    for (int i = 0; i < appliedCopies.size(); i++) {
      applied.add(TransactionRows.toModel(saved.get(1 + i), false));
    }
    List<Map.Entry<Transaction, String>> rejected = new ArrayList<>();
    for (int i = 0; i < rejectedCopies.size(); i++) {
      rejected.add(
          Map.entry(
              TransactionRows.toModel(saved.get(1 + appliedCopies.size() + i), false),
              rejectedTags.get(i)));
    }
    return new Result(leaderRow, applied, rejected);
  }

  /**
   * The siblings that may run now, in order (D-4): still pending, and per source exactly the next
   * pending rows of that source (for the leader's source, the next after the leader). The first gap
   * stops that source's siblings.
   */
  private List<TransactionEntity> inOrder(
      TransactionEntity leader, List<TransactionEntity> siblings) {
    if (siblings.isEmpty()) {
      return new ArrayList<>();
    }
    Set<String> sources = new HashSet<>();
    Instant upTo = Instant.MIN;
    for (TransactionEntity s : siblings) {
      sources.add(Objects.requireNonNull(s.getSource()));
      if (s.getCreatedAt().isAfter(upTo)) {
        upTo = s.getCreatedAt();
      }
    }
    int limit = 2 * Math.max(properties.batchSize(), siblings.size()) + 2;
    List<CoalescingRepository.PendingRow> pending = coalescing.pendingOf(sources, upTo, limit);
    CoalescingRepository.PendingRow lastTrusted =
        pending.size() >= limit ? pending.get(pending.size() - 1) : null;

    String leaderSource = Objects.requireNonNull(leader.getSource());
    long leaderRow = Objects.requireNonNull(leader.getId());
    Map<String, Deque<String>> next = new HashMap<>();
    Set<String> pendingIds = new HashSet<>();
    for (CoalescingRepository.PendingRow row : pending) {
      if (row.transactionId().equals(leader.getTransactionId())) {
        continue;
      }
      if (row.source().equals(leaderSource)
          && before(row.createdAt(), row.rowId(), leader.getCreatedAt(), leaderRow)) {
        continue; // already overtaken by the leader (a retried row, ADR 0002)
      }
      pendingIds.add(row.transactionId());
      next.computeIfAbsent(row.source(), k -> new ArrayDeque<>()).add(row.transactionId());
    }

    List<TransactionEntity> admitted = new ArrayList<>();
    Set<String> stopped = new HashSet<>();
    for (TransactionEntity s : siblings) {
      String source = Objects.requireNonNull(s.getSource());
      if (stopped.contains(source)) {
        continue;
      }
      if (lastTrusted != null
          && before(
              lastTrusted.createdAt(),
              lastTrusted.rowId(),
              s.getCreatedAt(),
              Objects.requireNonNull(s.getId()))) {
        stopped.add(source);
        continue;
      }
      if (!pendingIds.contains(s.getTransactionId())) {
        continue; // applied meanwhile
      }
      Deque<String> queue = next.get(source);
      if (queue != null && s.getTransactionId().equals(queue.peekFirst())) {
        queue.removeFirst();
        admitted.add(s);
      } else {
        stopped.add(source);
      }
    }
    return admitted;
  }

  private static boolean before(Instant at, long row, Instant otherAt, long otherRow) {
    int c = at.compareTo(otherAt);
    return c < 0 || (c == 0 && row < otherRow);
  }

  private Set<String> existingReferences(
      PreparedTransaction leaderCopy, List<TransactionEntity> siblings) {
    List<String> references = new ArrayList<>();
    references.add(leaderCopy.reference());
    siblings.forEach(s -> references.add(s.getReference() + QueueCopies.REFERENCE_SUFFIX));
    if (!properties.disableBatchReferenceCheck()) {
      return coalescing.existingReferences(references);
    }
    Set<String> existing = new HashSet<>();
    for (String reference : references) {
      if (transactions.existsByReference(reference)) {
        existing.add(reference);
      }
    }
    return existing;
  }

  private long rejectionEvent(PreparedTransaction copy) {
    Map<String, Object> payload = new LinkedHashMap<>();
    payload.put("event", QueuedRejectionWriter.EVENT);
    payload.put("transaction_id", copy.transactionId());
    payload.put("parent_transaction_id", copy.parentTransaction());
    return outbox.insert(
        OutboxEventType.WEBHOOK.name(),
        QueuedRejectionWriter.AGGREGATE_TYPE,
        copy.transactionId(),
        QueuedRejectionWriter.EVENT + ":" + copy.transactionId(),
        payload,
        outboxProperties.maxAttempts());
  }

  /** The batch's balances in memory, as {@link TransactionWriter} checks and moves them. */
  private static final class Balances {

    private final Map<String, BalanceEntity> loaded = new HashMap<>();
    private final Map<String, BalanceAmounts> amounts = new HashMap<>();
    private final Map<String, Long> fixedPrecision = new HashMap<>();
    private final Set<String> changed = new HashSet<>();
    private final Map<String, BigInteger> pendingDebit = new HashMap<>();
    private final Map<String, BigInteger> settledDebit = new HashMap<>();
    private final Map<String, @Nullable BigInteger> floors = new HashMap<>();
    private final QueuedDebits queuedDebits;

    Balances(List<BalanceEntity> rows, QueuedDebits queuedDebits) {
      this.queuedDebits = queuedDebits;
      for (BalanceEntity b : rows) {
        loaded.put(b.getBalanceId(), b);
        amounts.put(
            b.getBalanceId(),
            new BalanceAmounts(
                b.getCreditBalance(),
                b.getDebitBalance(),
                b.getInflightCreditBalance(),
                b.getInflightDebitBalance()));
      }
    }

    /** Checks and applies {@code t} in memory, or throws with nothing changed. */
    void apply(PreparedTransaction t) {
      BalanceEntity source = balance(t.source());
      BalanceEntity destination = balance(t.destination());
      check(t, source);
      check(t, destination);
      BalanceAmounts from = Objects.requireNonNull(amounts.get(t.source()));
      FundsCheck.check(
          from.balance(),
          from.inflightDebitBalance(),
          queuedDebit(t),
          t.preciseAmount(),
          t.allowOverdraft(),
          t.overdraftLimit(),
          t.precision());
      amounts.put(t.source(), from.debit(t.preciseAmount(), t.inflight()));
      lowerFloor(
          t.source(), FundsCheck.floor(t.allowOverdraft(), t.overdraftLimit(), t.precision()));
      amounts.put(
          t.destination(),
          Objects.requireNonNull(amounts.get(t.destination()))
              .credit(t.preciseAmount(), t.inflight()));
      for (BalanceEntity b : List.of(source, destination)) {
        changed.add(b.getBalanceId());
        if (b.getPrecision() == null) {
          fixedPrecision.putIfAbsent(b.getBalanceId(), t.precision());
        }
      }
      settled(t);
    }

    /** {@code t}'s parent is no longer pending: its debit leaves the source's queued debits. */
    void settled(PreparedTransaction t) {
      settledDebit.merge(t.source(), t.preciseAmount(), BigInteger::add);
    }

    /**
     * Ticket 16's term as the single path would see it now: every pending debit of the source
     * except this one and those the batch already settled.
     */
    private BigInteger queuedDebit(PreparedTransaction t) {
      if (!queuedDebits.appliesOnWorker(t)) {
        return BigInteger.ZERO;
      }
      BigInteger pending = pendingDebit.computeIfAbsent(t.source(), queuedDebits::pendingDebit);
      BigInteger result =
          pending
              .subtract(settledDebit.getOrDefault(t.source(), BigInteger.ZERO))
              .subtract(t.preciseAmount());
      return result.signum() < 0 ? BigInteger.ZERO : result;
    }

    /** D-1 and D-15 against the batch's view: a precision fixed earlier in it counts. */
    private void check(PreparedTransaction t, BalanceEntity b) {
      if (!t.currency().equals(b.getCurrency())) {
        TransactionWriter.checkCurrencyAndPrecision(t, b); // throws the currency mismatch
      }
      Long precision =
          b.getPrecision() != null ? b.getPrecision() : fixedPrecision.get(b.getBalanceId());
      if (precision != null && precision != t.precision()) {
        throw new ValidationException(
            ErrorCode.TXN_VALIDATION_ERROR,
            "precision mismatch: transaction precision %d does not match balance %s precision %d"
                .formatted(t.precision(), b.getBalanceId(), precision));
      }
    }

    private BalanceEntity balance(String balanceId) {
      BalanceEntity b = loaded.get(balanceId);
      if (b == null) {
        throw new NotFoundException(
            ErrorCode.BAL_NOT_FOUND, "Balance with ID '%s' not found".formatted(balanceId));
      }
      return b;
    }

    private void lowerFloor(String balanceId, @Nullable BigInteger floor) {
      if (!floors.containsKey(balanceId)) {
        floors.put(balanceId, floor);
        return;
      }
      BigInteger current = floors.get(balanceId);
      if (current == null) {
        return;
      }
      floors.put(balanceId, floor == null ? null : current.min(floor));
    }

    /** The floor of every debited balance (null: none), for {@code declareFloors} (D-107). */
    Map<String, @Nullable BigInteger> floors() {
      return floors;
    }

    /** Writes every changed hot balance to its shards, in balance id order (D-114). */
    void writeHot(HotBalanceWriter writer, String routingId) {
      for (String id : new TreeSet<>(changed)) {
        BalanceEntity b = Objects.requireNonNull(loaded.get(id));
        if (HotBalanceWriter.isHot(b)) {
          writer.write(
              b,
              HotBalanceWriter.amounts(b),
              Objects.requireNonNull(amounts.get(id)),
              routingId,
              b.getPrecision() == null ? fixedPrecision.get(id) : null);
        }
      }
    }

    /** The version-checked writes of every changed balance that is not hot, in balance id order. */
    List<CoalescingRepository.BalanceUpdate> updates() {
      Map<String, CoalescingRepository.BalanceUpdate> updates = new TreeMap<>();
      for (String id : changed) {
        BalanceEntity b = Objects.requireNonNull(loaded.get(id));
        if (HotBalanceWriter.isHot(b)) {
          continue;
        }
        BalanceAmounts a = Objects.requireNonNull(amounts.get(id));
        updates.put(
            id,
            new CoalescingRepository.BalanceUpdate(
                id,
                b.getVersion(),
                a.creditBalance(),
                a.debitBalance(),
                a.inflightCreditBalance(),
                a.inflightDebitBalance(),
                b.getPrecision() == null ? fixedPrecision.get(id) : null));
      }
      List<CoalescingRepository.BalanceUpdate> ordered = new ArrayList<>(updates.values());
      ordered.sort(Comparator.comparing(CoalescingRepository.BalanceUpdate::balanceId));
      return ordered;
    }
  }
}
