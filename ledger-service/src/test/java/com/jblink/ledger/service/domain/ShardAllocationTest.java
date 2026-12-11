package com.jblink.ledger.service.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.Combinators;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;
import org.junit.jupiter.api.Test;

/**
 * Jledger 14 (D-114): how a balance change is spread over a hot balance's shards once every shard
 * is locked (the slow path).
 */
class ShardAllocationTest {

  @Test
  void aCreditLandsOnTheStartShard() {
    Map<Integer, BalanceAmounts> changed =
        ShardAllocation.allocate(shards(10, 0, 5), 1, delta(30, 0, 0, 0));
    assertThat(changed).containsOnlyKeys(1);
    assertThat(changed.get(1)).isEqualTo(settled(30, 0));
  }

  @Test
  void aDebitDrainsShardsFromTheStartShardOnwardsWrappingAround() {
    Map<Integer, BalanceAmounts> changed =
        ShardAllocation.allocate(shards(10, 0, 5, 20), 3, delta(0, 30, 0, 0));
    assertThat(changed).containsOnlyKeys(3, 0);
    assertThat(changed.get(3)).isEqualTo(settled(20, 20));
    assertThat(changed.get(0)).isEqualTo(settled(10, 10));
  }

  // Overdraft: every positive shard is drained first, the rest goes negative on the start shard,
  // so the negative part equals the aggregate.
  @Test
  void anOverdraftDrainsEveryShardAndPutsTheRestOnTheStartShard() {
    Map<Integer, BalanceAmounts> changed =
        ShardAllocation.allocate(shards(10, 0, 5), 1, delta(0, 25, 0, 0));
    assertThat(changed.get(1)).isEqualTo(settled(0, 10));
    assertThat(changed.get(2)).isEqualTo(settled(5, 5));
    assertThat(changed.get(0)).isEqualTo(settled(10, 10));
  }

  @Test
  void aHoldCommitMovesTheInflightDebitOfTheShardsThatHoldIt() {
    List<BalanceAmounts> shards =
        List.of(
            new BalanceAmounts(n(50), n(0), n(0), n(20)),
            settled(0, 0),
            new BalanceAmounts(n(50), n(0), n(0), n(30)));
    Map<Integer, BalanceAmounts> changed =
        ShardAllocation.allocate(shards, 1, delta(0, 40, 0, -40));
    assertThat(changed.get(2)).isEqualTo(new BalanceAmounts(n(50), n(30), n(0), n(0)));
    assertThat(changed.get(0)).isEqualTo(new BalanceAmounts(n(50), n(10), n(0), n(10)));
    assertThat(changed).doesNotContainKey(1);
  }

  @Test
  void theStartShardIsAStableHashOfTheTransactionId() {
    assertThat(ShardAllocation.startShard("txn_a", 32))
        .isEqualTo(ShardAllocation.startShard("txn_a", 32))
        .isBetween(0, 31);
    assertThat(ShardAllocation.startShard("", 8)).isZero();
  }

  record Case(List<BalanceAmounts> shards, int start, BalanceAmounts delta) {}

  @Provide
  Arbitrary<Case> cases() {
    Arbitrary<BalanceAmounts> shard =
        Combinators.combine(
                Arbitraries.longs().between(0, 500),
                Arbitraries.longs().between(0, 500),
                Arbitraries.longs().between(0, 100),
                Arbitraries.longs().between(0, 100))
            .as((c, d, ic, id) -> new BalanceAmounts(n(c), n(d), n(ic), n(id)));
    Arbitrary<Long> amount = Arbitraries.longs().between(1, 800);
    Arbitrary<Integer> kind = Arbitraries.integers().between(0, 7);
    return Combinators.combine(
            shard.list().ofMinSize(8).ofMaxSize(8),
            amount,
            kind,
            Arbitraries.integers().between(0, 7))
        .as((shards, a, k, start) -> new Case(shards, start, op(shards, k, a)));
  }

  // Whatever the shards hold, the change lands exactly (aggregate before + delta), no shard
  // column goes negative, and no shard goes newly negative unless the aggregate itself does.
  @Property(tries = 3000)
  void theAggregateMovesByExactlyTheDeltaAndOnlyAnOverdraftMakesAShardNegative(
      @ForAll("cases") Case c) {
    Map<Integer, BalanceAmounts> changed =
        ShardAllocation.allocate(c.shards(), c.start(), c.delta());
    List<BalanceAmounts> after = new ArrayList<>(c.shards());
    changed.forEach(after::set);

    BalanceAmounts before = sum(c.shards());
    BalanceAmounts total = sum(after);
    assertThat(total).isEqualTo(plus(before, c.delta()));
    for (BalanceAmounts s : after) {
      assertThat(s.creditBalance().signum()).isNotNegative();
      assertThat(s.debitBalance().signum()).isNotNegative();
      assertThat(s.inflightCreditBalance().signum()).isNotNegative();
      assertThat(s.inflightDebitBalance().signum()).isNotNegative();
    }
    BigInteger aggregateAvailable = available(total);
    BigInteger negativeBefore = negativePart(c.shards());
    BigInteger negativeAfter = negativePart(after);
    // The negative part only grows by what the aggregate overdraws, never below the aggregate.
    assertThat(negativeAfter).isGreaterThanOrEqualTo(negativeBefore.min(aggregateAvailable));
  }

  /** A random op that the aggregate can carry (the app checks inflight remainders first). */
  private static BalanceAmounts op(List<BalanceAmounts> shards, int kind, long a) {
    BalanceAmounts agg = sum(shards);
    long ifc = agg.inflightCreditBalance().longValueExact();
    long ifd = agg.inflightDebitBalance().longValueExact();
    return switch (kind) {
      case 0 -> delta(a, 0, 0, 0);
      case 1 -> delta(0, a, 0, 0);
      case 2 -> delta(0, 0, a, 0);
      case 3 -> delta(0, 0, 0, a);
      case 4 -> ifd == 0 ? delta(a, 0, 0, 0) : delta(0, Math.min(a, ifd), 0, -Math.min(a, ifd));
      case 5 -> ifd == 0 ? delta(0, a, 0, 0) : delta(0, 0, 0, -Math.min(a, ifd));
      case 6 -> ifc == 0 ? delta(a, 0, 0, 0) : delta(Math.min(a, ifc), 0, -Math.min(a, ifc), 0);
      default -> delta(a, a / 2, 0, 0);
    };
  }

  private static BigInteger available(BalanceAmounts a) {
    return a.balance().subtract(a.inflightDebitBalance());
  }

  private static BigInteger negativePart(List<BalanceAmounts> shards) {
    return shards.stream()
        .map(s -> available(s).min(BigInteger.ZERO))
        .reduce(BigInteger.ZERO, BigInteger::add);
  }

  private static BalanceAmounts sum(List<BalanceAmounts> shards) {
    BalanceAmounts total = BalanceAmounts.EMPTY;
    for (BalanceAmounts s : shards) {
      total = plus(total, s);
    }
    return total;
  }

  private static BalanceAmounts plus(BalanceAmounts a, BalanceAmounts b) {
    return new BalanceAmounts(
        a.creditBalance().add(b.creditBalance()),
        a.debitBalance().add(b.debitBalance()),
        a.inflightCreditBalance().add(b.inflightCreditBalance()),
        a.inflightDebitBalance().add(b.inflightDebitBalance()));
  }

  private static List<BalanceAmounts> shards(long... credits) {
    List<BalanceAmounts> result = new ArrayList<>();
    for (long c : credits) {
      result.add(settled(c, 0));
    }
    return result;
  }

  private static BalanceAmounts settled(long credit, long debit) {
    return new BalanceAmounts(n(credit), n(debit), BigInteger.ZERO, BigInteger.ZERO);
  }

  /** A change as a signed four-component vector (BalanceAmounts fields may be negative here). */
  private static BalanceAmounts delta(
      long credit, long debit, long inflightCredit, long inflightDebit) {
    return new BalanceAmounts(n(credit), n(debit), n(inflightCredit), n(inflightDebit));
  }

  private static BigInteger n(long v) {
    return BigInteger.valueOf(v);
  }
}
