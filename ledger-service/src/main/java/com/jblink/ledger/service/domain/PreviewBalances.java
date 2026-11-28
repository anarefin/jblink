package com.jblink.ledger.service.domain;

import com.jblink.ledger.common.exception.ConflictException;
import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.service.model.TransactionPreview.BalanceProjection;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * The in-memory working set of a dry run (03 §10; Jblink {@code previewBalanceSet}): each balance
 * touched, as read and as projected, in the order first touched. A balance touched twice
 * accumulates, so a split, a refund of several legs or a cumulative batch is projected as it would
 * really run, one movement after another. Every movement runs the checks of the real write path
 * (currency D-1, precision D-15, funds and overdraft 03 §6, the inflight sums IF-3/IF-4) and is
 * all-or-nothing: a refused movement leaves the set as it was. Pure; nothing here reads or writes
 * the ledger.
 */
public final class PreviewBalances {

  public static final String SOURCE = "source";
  public static final String DESTINATION = "destination";

  /**
   * "Optimistic locking failure" of a write whose two sides are one balance row (Jblink parity).
   */
  public static final String SAME_ROW =
      "Optimistic locking failure: balance with ID '%s' may have been updated or deleted by"
          + " another transaction";

  /**
   * A balance as read.
   *
   * @param precision {@code null} until its first transaction fixes it (D-15)
   * @param queuedDebit the {@code queued_debit} the path's funds check subtracts (03 §9, D-14), or
   *     zero
   * @param virtual an {@code @indicator} that does not exist yet
   */
  public record Snapshot(
      String balanceId,
      String currency,
      @Nullable Long precision,
      BalanceAmounts amounts,
      BigInteger queuedDebit,
      boolean virtual) {

    /** An {@code @indicator} a real call would create, in the transaction's currency (D-15). */
    public static Snapshot virtual(String indicator, String currency) {
      return new Snapshot(indicator, currency, null, BalanceAmounts.EMPTY, BigInteger.ZERO, true);
    }
  }

  private static final class Entry {
    final Snapshot before;
    final String role;
    BalanceAmounts amounts;
    @Nullable Long precision;

    Entry(Snapshot before, String role) {
      this.before = before;
      this.role = role;
      this.amounts = before.amounts();
      this.precision = before.precision();
    }
  }

  private final Map<String, Entry> byId = new LinkedHashMap<>();

  /** Whether {@code balanceId} was already read into this set. */
  public boolean has(String balanceId) {
    return byId.containsKey(balanceId);
  }

  /** Adds {@code snapshot} unless its balance is already here; the first role sticks. */
  public void add(Snapshot snapshot, String role) {
    byId.putIfAbsent(snapshot.balanceId(), new Entry(snapshot, role));
  }

  /** The projected amounts of {@code balanceId}. */
  public BalanceAmounts amounts(String balanceId) {
    return entry(balanceId).amounts;
  }

  /** The projected amounts of every balance read so far, by balance id. */
  public Map<String, BalanceAmounts> amountsById() {
    Map<String, BalanceAmounts> out = new LinkedHashMap<>();
    byId.forEach((id, e) -> out.put(id, e.amounts));
    return out;
  }

  /** The currency (D-1) and precision (D-15) check of {@code balanceId} as projected. */
  public void check(String balanceId, String currency, long precision) {
    check(entry(balanceId), currency, precision);
  }

  /** {@code balanceId} as read and as projected. */
  public BalanceProjection projection(String balanceId) {
    Entry e = entry(balanceId);
    return new BalanceProjection(
        e.before.balanceId(),
        e.role,
        e.before.currency(),
        e.before.virtual(),
        e.before.amounts(),
        e.amounts,
        e.before.queuedDebit());
  }

  /**
   * A transfer of {@code amount} (03 §4 steps 6-8): currency and precision of both sides, the funds
   * check of the source, then debit and credit (the inflight sums when {@code inflight}). A
   * balance's precision is fixed by its first movement, as the real write fixes it.
   *
   * @param subtractQueued whether the funds check subtracts the source's queued debit (D-14)
   * @param sameRowConflicts a write whose sides resolve to one row fails as the real sync write
   *     does (a version conflict) after the funds check
   */
  public void transfer(
      String sourceId,
      String destinationId,
      BigInteger amount,
      boolean inflight,
      String currency,
      long precision,
      boolean allowOverdraft,
      BigDecimal overdraftLimit,
      boolean subtractQueued,
      boolean sameRowConflicts) {
    Entry source = entry(sourceId);
    Entry destination = entry(destinationId);
    check(source, currency, precision);
    check(destination, currency, precision);
    FundsCheck.check(
        source.amounts.balance(),
        source.amounts.inflightDebitBalance(),
        subtractQueued ? source.before.queuedDebit() : BigInteger.ZERO,
        amount,
        allowOverdraft,
        overdraftLimit,
        precision);
    if (source == destination && sameRowConflicts) {
      throw new ConflictException(ErrorCode.GEN_CONFLICT, SAME_ROW.formatted(sourceId));
    }
    BalanceAmounts debited = source.amounts.debit(amount, inflight);
    source.amounts = debited;
    destination.amounts = destination.amounts.credit(amount, inflight);
    fix(source, precision);
    fix(destination, precision);
  }

  /** A commit of {@code x} from a hold (IF-3). */
  public void commit(String sourceId, String destinationId, BigInteger x) {
    Entry source = entry(sourceId);
    Entry destination = entry(destinationId);
    BalanceAmounts src = InflightSettlement.commitDebit(source.amounts, x);
    BalanceAmounts dst =
        InflightSettlement.commitCredit(source == destination ? src : destination.amounts, x);
    source.amounts = src;
    destination.amounts = dst;
  }

  /** A void releasing {@code r} of a hold (IF-4). */
  public void release(String sourceId, String destinationId, BigInteger r) {
    Entry source = entry(sourceId);
    Entry destination = entry(destinationId);
    BalanceAmounts src = InflightSettlement.releaseDebit(source.amounts, r);
    BalanceAmounts dst =
        InflightSettlement.releaseCredit(source == destination ? src : destination.amounts, r);
    source.amounts = src;
    destination.amounts = dst;
  }

  /** Each balance before and after, in the order first touched. */
  public List<BalanceProjection> projections() {
    List<BalanceProjection> out = new ArrayList<>(byId.size());
    for (String id : byId.keySet()) {
      out.add(projection(id));
    }
    return out;
  }

  /** The same balances as read, with nothing applied: a refused projection's outcome. */
  public List<BalanceProjection> unchanged() {
    return projections().stream()
        .map(p ->
            new BalanceProjection(
                p.balanceId(),
                p.role(),
                p.currency(),
                p.virtual(),
                p.current(),
                p.current(),
                p.queuedDebit()))
        .toList();
  }

  private static void check(Entry e, String currency, long precision) {
    BalanceChecks.currencyAndPrecision(
        currency, precision, e.before.balanceId(), e.before.currency(), e.precision);
  }

  private static void fix(Entry e, long precision) {
    if (e.precision == null) {
      e.precision = precision;
    }
  }

  private Entry entry(String balanceId) {
    Entry e = byId.get(balanceId);
    if (e == null) {
      throw new IllegalStateException("balance " + balanceId + " was not read into the preview");
    }
    return e;
  }
}
