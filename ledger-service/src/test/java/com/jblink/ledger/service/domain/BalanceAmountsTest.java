package com.jblink.ledger.service.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigInteger;
import java.util.List;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.constraints.LongRange;
import net.jqwik.api.constraints.Size;
import org.junit.jupiter.api.Test;

/**
 * 03 §4 step 8 and BAL-1..3. Ports Jblink {@code model/model_test.go TestUpdateBalances}, {@code
 * TestUpdateBalances_CreditEqualsDebit} and {@code precision_edge_test.go
 * TestUpdateBalances_Conservation}.
 */
class BalanceAmountsTest {

  private static BigInteger n(long v) {
    return BigInteger.valueOf(v);
  }

  // TestUpdateBalances: the source is debited, the destination credited, both recomputed.
  @Test
  void applyingDebitsTheSourceAndCreditsTheDestination() {
    BalanceAmounts source = BalanceAmounts.EMPTY.credit(n(1000), false);
    BalanceAmounts destination = BalanceAmounts.EMPTY.credit(n(500), false);

    BalanceAmounts debited = source.debit(n(200), false);
    BalanceAmounts credited = destination.credit(n(200), false);

    assertThat(debited.debitBalance()).isEqualTo(n(200));
    assertThat(debited.balance()).isEqualTo(n(800));
    assertThat(credited.creditBalance()).isEqualTo(n(700));
    assertThat(credited.balance()).isEqualTo(n(700));
  }

  // TestUpdateBalances_CreditEqualsDebit: no rate, 1:1; a balance may go negative.
  @Test
  void theDestinationGetsExactlyWhatTheSourceLoses() {
    BalanceAmounts source = BalanceAmounts.EMPTY.debit(n(10000), false);
    BalanceAmounts destination = BalanceAmounts.EMPTY.credit(n(10000), false);
    assertThat(source.balance()).isEqualTo(n(-10000));
    assertThat(destination.balance()).isEqualTo(n(10000));
  }

  @Test
  void inflightMovesOnlyTheInflightSums() {
    BalanceAmounts source = BalanceAmounts.EMPTY.debit(n(300), true);
    BalanceAmounts destination = BalanceAmounts.EMPTY.credit(n(300), true);
    assertThat(source.inflightDebitBalance()).isEqualTo(n(300));
    assertThat(source.inflightBalance()).isEqualTo(n(-300));
    assertThat(source.balance()).isZero();
    assertThat(destination.inflightCreditBalance()).isEqualTo(n(300));
    assertThat(destination.inflightBalance()).isEqualTo(n(300));
    assertThat(destination.debitBalance()).isZero();
  }

  @Test
  void aNegativeAmountIsRefused() {
    assertThatThrownBy(() -> BalanceAmounts.EMPTY.debit(n(-1), false))
        .isInstanceOf(IllegalArgumentException.class);
  }

  // TestUpdateBalances_Conservation, BAL-1, BAL-2, BAL-3 after random operation sequences.
  @Property
  void everySequenceKeepsTheBalanceEquationsAndConservesMoney(
      @ForAll @Size(max = 40) List<@LongRange(min = 0, max = 1_000_000_000L) Long> amounts,
      @ForAll @Size(max = 40) List<Boolean> inflight) {
    BalanceAmounts a = BalanceAmounts.EMPTY;
    BalanceAmounts b = BalanceAmounts.EMPTY;
    for (int i = 0; i < amounts.size(); i++) {
      boolean held = i < inflight.size() && inflight.get(i);
      BigInteger amount = n(amounts.get(i));
      if (i % 2 == 0) {
        a = a.debit(amount, held);
        b = b.credit(amount, held);
      } else {
        b = b.debit(amount, held);
        a = a.credit(amount, held);
      }
    }
    for (BalanceAmounts x : List.of(a, b)) {
      assertThat(x.balance()).isEqualTo(x.creditBalance().subtract(x.debitBalance()));
      assertThat(x.inflightBalance())
          .isEqualTo(x.inflightCreditBalance().subtract(x.inflightDebitBalance()));
      assertThat(x.creditBalance().signum()).isNotNegative();
      assertThat(x.debitBalance().signum()).isNotNegative();
      assertThat(x.inflightCreditBalance().signum()).isNotNegative();
      assertThat(x.inflightDebitBalance().signum()).isNotNegative();
    }
    assertThat(a.balance().add(b.balance())).isZero();
    assertThat(a.inflightBalance().add(b.inflightBalance())).isZero();
  }
}
