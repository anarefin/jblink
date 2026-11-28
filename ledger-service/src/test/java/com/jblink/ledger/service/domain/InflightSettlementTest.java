package com.jblink.ledger.service.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.LedgerException;
import java.math.BigInteger;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.constraints.LongRange;
import org.junit.jupiter.api.Test;

/**
 * The commit and void math of 03 §7 (IF-2..IF-4; 10 §4): partial, full, over-commit, and a commit
 * after a partial commit followed by a void, on the amounts of both balances. Ports Jblink {@code
 * model/model_test.go} ({@code TestCommitInflightDebit}, {@code TestRollbackInflight*}) and the
 * amount checks of {@code transaction_inflight.go}.
 */
class InflightSettlementTest {

  static final BigInteger HOLD = BigInteger.valueOf(10_000);

  /** Source and destination after a 10000 hold (IF-1). */
  static final BalanceAmounts SOURCE = BalanceAmounts.EMPTY.debit(HOLD, true);

  static final BalanceAmounts DESTINATION = BalanceAmounts.EMPTY.credit(HOLD, true);

  @Test
  void aFullCommitMovesTheWholeHoldIntoTheMainBalances() {
    BigInteger x = InflightSettlement.commitAmount(HOLD, HOLD, null, "USD", 100);

    BalanceAmounts src = InflightSettlement.commitDebit(SOURCE, x);
    BalanceAmounts dst = InflightSettlement.commitCredit(DESTINATION, x);

    assertThat(x).isEqualTo(HOLD);
    assertThat(src.balance()).isEqualTo(BigInteger.valueOf(-10_000));
    assertThat(src.inflightBalance()).isZero();
    assertThat(src.inflightDebitBalance()).isZero();
    assertThat(dst.balance()).isEqualTo(HOLD);
    assertThat(dst.inflightBalance()).isZero();
  }

  @Test
  void aPartialCommitLeavesTheRestHeld() {
    BigInteger x =
        InflightSettlement.commitAmount(HOLD, HOLD, BigInteger.valueOf(3000), "USD", 100);

    BalanceAmounts src = InflightSettlement.commitDebit(SOURCE, x);
    BalanceAmounts dst = InflightSettlement.commitCredit(DESTINATION, x);

    assertThat(src.balance()).isEqualTo(BigInteger.valueOf(-3000));
    assertThat(src.inflightBalance()).isEqualTo(BigInteger.valueOf(-7000));
    assertThat(dst.balance()).isEqualTo(BigInteger.valueOf(3000));
    assertThat(dst.inflightBalance()).isEqualTo(BigInteger.valueOf(7000));
    assertThat(InflightSettlement.remaining(HOLD, x)).isEqualTo(BigInteger.valueOf(7000));
  }

  @Test
  void aCommitAfterAPartialCommitThenAVoidReleasesOnlyTheRemainder() {
    BigInteger first =
        InflightSettlement.commitAmount(HOLD, HOLD, BigInteger.valueOf(2000), "USD", 100);
    BalanceAmounts src = InflightSettlement.commitDebit(SOURCE, first);
    BalanceAmounts dst = InflightSettlement.commitCredit(DESTINATION, first);
    BigInteger committed = first;

    BigInteger second =
        InflightSettlement.commitAmount(
            HOLD,
            InflightSettlement.remaining(HOLD, committed),
            BigInteger.valueOf(3000),
            "USD",
            100);
    src = InflightSettlement.commitDebit(src, second);
    dst = InflightSettlement.commitCredit(dst, second);
    committed = committed.add(second);

    BigInteger released =
        InflightSettlement.voidAmount(InflightSettlement.remaining(HOLD, committed));
    src = InflightSettlement.releaseDebit(src, released);
    dst = InflightSettlement.releaseCredit(dst, released);

    assertThat(released).isEqualTo(BigInteger.valueOf(5000));
    assertThat(src.balance()).isEqualTo(BigInteger.valueOf(-5000));
    assertThat(src.inflightBalance()).isZero();
    assertThat(dst.balance()).isEqualTo(BigInteger.valueOf(5000));
    assertThat(dst.inflightBalance()).isZero();
  }

  @Test
  void aCommitAboveTheRemainderIsCommitAmountExceeded() {
    assertCode(
        () ->
            InflightSettlement.commitAmount(
                HOLD, BigInteger.valueOf(7000), BigInteger.valueOf(7001), "USD", 100),
        ErrorCode.TXN_COMMIT_AMOUNT_EXCEEDED,
        "cannot commit more than the remaining amount. Available: USD70, Requested: USD70.01");
  }

  @Test
  void aCommitAboveTheHoldIsCommitAmountExceeded() {
    assertCode(
        () -> InflightSettlement.commitAmount(HOLD, HOLD, BigInteger.valueOf(10_001), "USD", 100),
        ErrorCode.TXN_COMMIT_AMOUNT_EXCEEDED,
        "cannot commit more than the original transaction amount");
  }

  @Test
  void nothingRemainingIsAlreadyCommittedForACommitAndAVoid() {
    assertCode(
        () -> InflightSettlement.commitAmount(HOLD, BigInteger.ZERO, null, "USD", 100),
        ErrorCode.TXN_ALREADY_COMMITTED,
        InflightSettlement.ALREADY_COMMITTED);
    assertCode(
        () -> InflightSettlement.voidAmount(BigInteger.ZERO),
        ErrorCode.TXN_ALREADY_COMMITTED,
        InflightSettlement.VOID_ALREADY_COMMITTED);
  }

  @Test
  void aNonPositiveCommitIsInvalidAmount() {
    assertCode(
        () -> InflightSettlement.commitAmount(HOLD, HOLD, BigInteger.ZERO, "USD", 100),
        ErrorCode.TXN_INVALID_AMOUNT,
        InflightSettlement.NOT_POSITIVE);
    assertCode(
        () -> InflightSettlement.commitAmount(HOLD, HOLD, BigInteger.valueOf(-1), "USD", 100),
        ErrorCode.TXN_INVALID_AMOUNT,
        InflightSettlement.NOT_POSITIVE);
  }

  // IF-3: a balance whose inflight sums cannot cover the commit is refused.
  @Test
  void aBalanceWithoutTheInflightFundsIsInsufficientFunds() {
    assertCode(
        () -> InflightSettlement.commitDebit(BalanceAmounts.EMPTY, BigInteger.ONE),
        ErrorCode.TXN_INSUFFICIENT_FUNDS,
        "insufficient inflight debit balance: have 0, need 1");
    assertCode(
        () -> InflightSettlement.releaseCredit(BalanceAmounts.EMPTY, BigInteger.ONE),
        ErrorCode.TXN_INSUFFICIENT_FUNDS,
        "insufficient inflight credit balance");
  }

  // BAL-1, BAL-2 and conservation: any split of a hold into commits and a void ends with the
  // committed sum moved and nothing left held.
  @Property
  void commitsThenAVoidConserveTheHold(
      @ForAll @LongRange(min = 1, max = 1_000_000) long hold,
      @ForAll @LongRange(min = 0, max = 100) long firstPct,
      @ForAll @LongRange(min = 0, max = 100) long secondPct) {
    BigInteger h = BigInteger.valueOf(hold);
    BalanceAmounts src = BalanceAmounts.EMPTY.debit(h, true);
    BalanceAmounts dst = BalanceAmounts.EMPTY.credit(h, true);
    BigInteger committed = BigInteger.ZERO;
    for (long pct : new long[] {firstPct, secondPct}) {
      BigInteger remaining = InflightSettlement.remaining(h, committed);
      BigInteger want = remaining.multiply(BigInteger.valueOf(pct)).divide(BigInteger.valueOf(100));
      if (want.signum() == 0 || remaining.signum() == 0) {
        continue;
      }
      BigInteger x = InflightSettlement.commitAmount(h, remaining, want, "USD", 1);
      src = InflightSettlement.commitDebit(src, x);
      dst = InflightSettlement.commitCredit(dst, x);
      committed = committed.add(x);
    }
    BigInteger remaining = InflightSettlement.remaining(h, committed);
    if (remaining.signum() > 0) {
      BigInteger r = InflightSettlement.voidAmount(remaining);
      src = InflightSettlement.releaseDebit(src, r);
      dst = InflightSettlement.releaseCredit(dst, r);
    }
    assertThat(src.balance()).isEqualTo(committed.negate());
    assertThat(dst.balance()).isEqualTo(committed);
    assertThat(src.inflightBalance()).isZero();
    assertThat(dst.inflightBalance()).isZero();
    assertThat(src.creditBalance().subtract(src.debitBalance())).isEqualTo(src.balance());
  }

  private static void assertCode(Runnable call, ErrorCode code, String message) {
    assertThatThrownBy(call::run)
        .isInstanceOfSatisfying(LedgerException.class, e -> assertThat(e.code()).isEqualTo(code))
        .hasMessageContaining(message);
  }
}
