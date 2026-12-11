package com.jblink.ledger.service.domain;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.CRC32;

/**
 * How a change to a hot balance is spread over its shards (jledger 14, Q12, D-114). Used on the
 * slow path, when every shard of the balance is locked; the fast path applies the whole change to
 * one shard instead.
 *
 * <p>The change is split into primitive moves, applied in this order: credits and inflight credits
 * (to the start shard), credit commits and releases (from shards holding inflight credit), debit
 * releases and commits (from shards holding inflight debit), then debits and inflight debits, which
 * drain the shards' positive available amounts from the start shard onwards (wrapping) and put any
 * rest, an overdraft, on the start shard. So a shard only goes newly negative when every shard has
 * been drained, and the sum of the negative parts never passes the aggregate: the invariant the
 * {@code balance_shards_guard_floor} trigger relies on.
 */
public final class ShardAllocation {

  private ShardAllocation() {}

  /** The first shard a transaction tries: a stable hash of its id modulo {@code shardCount}. */
  public static int startShard(String transactionId, int shardCount) {
    CRC32 crc = new CRC32();
    crc.update(transactionId.getBytes(StandardCharsets.UTF_8));
    return (int) (crc.getValue() % shardCount);
  }

  /**
   * Spreads {@code delta} (signed components, credit and debit never negative) over {@code shards}
   * (index = shard number).
   *
   * @return the new amounts of every shard that changed, by shard number
   * @throws IllegalStateException when the shards do not hold the inflight amount a commit or
   *     release needs (the caller's view of the aggregate was stale)
   */
  public static Map<Integer, BalanceAmounts> allocate(
      List<BalanceAmounts> shards, int start, BalanceAmounts delta) {
    if (delta.creditBalance().signum() < 0 || delta.debitBalance().signum() < 0) {
      throw new IllegalArgumentException("credit and debit sums never decrease");
    }
    Work work = new Work(shards, start);
    BigInteger credit = delta.creditBalance();
    BigInteger debit = delta.debitBalance();
    BigInteger inflightCredit = delta.inflightCreditBalance();
    BigInteger inflightDebit = delta.inflightDebitBalance();

    BigInteger commitCredit = BigInteger.ZERO;
    BigInteger releaseCredit = BigInteger.ZERO;
    if (inflightCredit.signum() < 0) {
      commitCredit = inflightCredit.negate().min(credit);
      releaseCredit = inflightCredit.negate().subtract(commitCredit);
      credit = credit.subtract(commitCredit);
      inflightCredit = BigInteger.ZERO;
    }
    BigInteger commitDebit = BigInteger.ZERO;
    BigInteger releaseDebit = BigInteger.ZERO;
    if (inflightDebit.signum() < 0) {
      commitDebit = inflightDebit.negate().min(debit);
      releaseDebit = inflightDebit.negate().subtract(commitDebit);
      debit = debit.subtract(commitDebit);
      inflightDebit = BigInteger.ZERO;
    }

    work.onStart(new BalanceAmounts(credit, BigInteger.ZERO, inflightCredit, BigInteger.ZERO));
    work.fromHeld(Move.COMMIT_CREDIT, commitCredit);
    work.fromHeld(Move.RELEASE_CREDIT, releaseCredit);
    work.fromHeld(Move.RELEASE_DEBIT, releaseDebit);
    work.fromHeld(Move.COMMIT_DEBIT, commitDebit);
    work.drain(false, debit);
    work.drain(true, inflightDebit);
    return work.changed;
  }

  private enum Move {
    COMMIT_CREDIT,
    RELEASE_CREDIT,
    RELEASE_DEBIT,
    COMMIT_DEBIT
  }

  private static final class Work {
    private final List<BalanceAmounts> shards;
    private final int start;
    private final Map<Integer, BalanceAmounts> changed = new TreeMap<>();

    Work(List<BalanceAmounts> shards, int start) {
      this.shards = new ArrayList<>(shards);
      this.start = start;
    }

    void onStart(BalanceAmounts add) {
      if (add.creditBalance().signum() > 0 || add.inflightCreditBalance().signum() > 0) {
        set(start, plus(shards.get(start), add));
      }
    }

    void fromHeld(Move move, BigInteger amount) {
      BigInteger rest = amount;
      for (int i = 0; i < shards.size() && rest.signum() > 0; i++) {
        int k = (start + i) % shards.size();
        BalanceAmounts s = shards.get(k);
        boolean credit = move == Move.COMMIT_CREDIT || move == Move.RELEASE_CREDIT;
        BigInteger held = credit ? s.inflightCreditBalance() : s.inflightDebitBalance();
        BigInteger take = held.min(rest);
        if (take.signum() <= 0) {
          continue;
        }
        BigInteger zero = BigInteger.ZERO;
        BalanceAmounts change =
            switch (move) {
              case COMMIT_CREDIT -> new BalanceAmounts(take, zero, take.negate(), zero);
              case RELEASE_CREDIT -> new BalanceAmounts(zero, zero, take.negate(), zero);
              case RELEASE_DEBIT -> new BalanceAmounts(zero, zero, zero, take.negate());
              case COMMIT_DEBIT -> new BalanceAmounts(zero, take, zero, take.negate());
            };
        set(k, plus(s, change));
        rest = rest.subtract(take);
      }
      if (rest.signum() > 0) {
        throw new IllegalStateException(
            "the shards hold less inflight than the " + move + " of " + amount + " needs");
      }
    }

    void drain(boolean inflight, BigInteger amount) {
      BigInteger rest = amount;
      for (int i = 0; i < shards.size() && rest.signum() > 0; i++) {
        int k = (start + i) % shards.size();
        BalanceAmounts s = shards.get(k);
        BigInteger take = s.balance().subtract(s.inflightDebitBalance()).min(rest);
        if (take.signum() > 0) {
          set(k, s.debit(take, inflight));
          rest = rest.subtract(take);
        }
      }
      if (rest.signum() > 0) {
        set(start, shards.get(start).debit(rest, inflight));
      }
    }

    private void set(int k, BalanceAmounts amounts) {
      shards.set(k, amounts);
      changed.put(k, amounts);
    }

    private static BalanceAmounts plus(BalanceAmounts a, BalanceAmounts b) {
      return new BalanceAmounts(
          a.creditBalance().add(b.creditBalance()),
          a.debitBalance().add(b.debitBalance()),
          a.inflightCreditBalance().add(b.inflightCreditBalance()),
          a.inflightDebitBalance().add(b.inflightDebitBalance()));
    }
  }
}
