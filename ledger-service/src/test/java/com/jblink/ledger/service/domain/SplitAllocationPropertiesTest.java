package com.jblink.ledger.service.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.jblink.ledger.common.exception.ValidationException;
import com.jblink.ledger.service.domain.SplitAllocation.Leg;
import com.jblink.ledger.service.domain.SplitAllocation.Share;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.Combinators;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;
import net.jqwik.api.constraints.LongRange;
import net.jqwik.api.constraints.Size;

/**
 * SP-1 (Σ legs == total), split determinism, and BAL-1/BAL-2 on every balance after random split
 * sequences (03 §5, 10 §4).
 */
class SplitAllocationPropertiesTest {

  record Split(long total, List<Share> shares, boolean onSources) {}

  @Provide
  Arbitrary<Share> share() {
    Arbitrary<String> id = Arbitraries.of("b0", "b1", "b2", "b3", "b4", "b5");
    Arbitrary<String> distribution =
        Arbitraries.oneOf(
            Arbitraries.integers().between(0, 60).map(p -> p + "%"),
            Arbitraries.bigDecimals()
                .between(java.math.BigDecimal.ZERO, java.math.BigDecimal.valueOf(100))
                .ofScale(2)
                .map(java.math.BigDecimal::toPlainString),
            Arbitraries.integers().between(0, 2000).map(i -> i + ""),
            Arbitraries.just("left"));
    return Combinators.combine(id, distribution).as((i, d) -> new Share(i, d, ""));
  }

  @Provide
  Arbitrary<Split> split() {
    return Combinators.combine(
            Arbitraries.longs().between(0, 10_000_000),
            share().list().ofMinSize(1).ofMaxSize(5),
            Arbitraries.of(true, false))
        .as(Split::new);
  }

  // SP-1 and determinism: every accepted input gives legs that sum to the total, every time.
  @Property(tries = 2000)
  void legsSumToTheTotalAndAreDeterministic(@ForAll("split") Split s) {
    List<Leg> legs;
    try {
      legs = SplitAllocation.legs(BigInteger.valueOf(s.total()), s.shares(), 100);
    } catch (ValidationException refused) {
      return;
    }
    BigInteger sum = legs.stream().map(Leg::amount).reduce(BigInteger.ZERO, BigInteger::add);
    // A repeated or zero-fixed identifier gives no extra leg, so the sum is over distinct legs.
    assertThat(sum).isEqualTo(BigInteger.valueOf(s.total()));
    assertThat(legs).allSatisfy(l -> assertThat(l.amount().signum()).isNotNegative());
    assertThat(SplitAllocation.legs(BigInteger.valueOf(s.total()), s.shares(), 100))
        .isEqualTo(legs);
  }

  // BAL-1, BAL-2 and conservation after random split sequences between six balances and a hub.
  @Property(tries = 300)
  void balanceEquationsHoldAfterRandomSplitSequences(
      @ForAll @Size(min = 1, max = 20) List<@net.jqwik.api.From("split") Split> splits,
      @ForAll @LongRange(min = 0, max = 1) long inflightEvery) {
    Map<String, BalanceAmounts> balances = new HashMap<>();
    List<String> all = new ArrayList<>(List.of("hub", "b0", "b1", "b2", "b3", "b4", "b5"));
    all.forEach(b -> balances.put(b, BalanceAmounts.EMPTY));
    int n = 0;
    for (Split s : splits) {
      List<Leg> legs;
      try {
        legs = SplitAllocation.legs(BigInteger.valueOf(s.total()), s.shares(), 100);
      } catch (ValidationException refused) {
        continue;
      }
      boolean inflight = inflightEvery == 1 && n++ % 2 == 0;
      for (Leg leg : legs) {
        if (leg.amount().signum() == 0) {
          continue;
        }
        String src = s.onSources() ? leg.identifier() : "hub";
        String dst = s.onSources() ? "hub" : leg.identifier();
        balances.put(src, balances.get(src).debit(leg.amount(), inflight));
        balances.put(dst, balances.get(dst).credit(leg.amount(), inflight));
      }
    }
    BigInteger total = BigInteger.ZERO;
    BigInteger inflightTotal = BigInteger.ZERO;
    for (String b : all) {
      BalanceAmounts a = balances.get(b);
      assertThat(a.balance()).isEqualTo(a.creditBalance().subtract(a.debitBalance()));
      assertThat(a.inflightBalance())
          .isEqualTo(a.inflightCreditBalance().subtract(a.inflightDebitBalance()));
      assertThat(a.creditBalance().signum()).isNotNegative();
      assertThat(a.debitBalance().signum()).isNotNegative();
      total = total.add(a.balance());
      inflightTotal = inflightTotal.add(a.inflightBalance());
    }
    assertThat(total).isZero();
    assertThat(inflightTotal).isZero();
  }
}
