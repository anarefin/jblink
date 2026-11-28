package com.jblink.ledger.service.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.LedgerException;
import com.jblink.ledger.common.exception.ValidationException;
import com.jblink.ledger.service.domain.PreviewBalances.Snapshot;
import com.jblink.ledger.service.model.TransactionPreview;
import com.jblink.ledger.service.model.TransactionPreview.BalanceProjection;
import java.math.BigDecimal;
import java.math.BigInteger;
import org.junit.jupiter.api.Test;

/** The dry-run working set (03 §10): the real checks, all-or-nothing, accumulating. */
class PreviewBalancesTest {

  static final BigInteger HUNDRED = BigInteger.valueOf(10_000);

  @Test
  void aTransferMovesBothSidesAndAccumulates() {
    PreviewBalances set = funded(HUNDRED, BigInteger.ZERO);
    transfer(set, 3000, false);
    transfer(set, 2000, true);

    BalanceProjection source = set.projection("a");
    assertThat(source.current().balance()).isEqualTo(HUNDRED);
    assertThat(source.resulting().balance()).isEqualTo(BigInteger.valueOf(7000));
    assertThat(source.resulting().inflightDebitBalance()).isEqualTo(BigInteger.valueOf(2000));
    assertThat(source.resultingAvailable()).isEqualTo(BigInteger.valueOf(5000));
    assertThat(set.projection("b").resulting().balance()).isEqualTo(BigInteger.valueOf(3000));
    assertThat(set.projections())
        .extracting(BalanceProjection::role)
        .containsExactly(PreviewBalances.SOURCE, PreviewBalances.DESTINATION);
  }

  // TestAvailableBalanceMatchesEnforcement: available subtracts inflight and queued debits.
  @Test
  void theFundsCheckSeesQueuedDebitsOnlyWhenAsked() {
    PreviewBalances set = funded(HUNDRED, BigInteger.valueOf(8000));
    assertThat(set.projection("a").currentAvailable()).isEqualTo(BigInteger.valueOf(2000));
    assertThatThrownBy(() ->
            set.transfer(
                "a",
                "b",
                BigInteger.valueOf(5000),
                false,
                "USD",
                100,
                false,
                BigDecimal.ZERO,
                true,
                true))
        .isInstanceOfSatisfying(
            LedgerException.class,
            e -> assertThat(e.code()).isEqualTo(ErrorCode.TXN_INSUFFICIENT_FUNDS));
    assertThat(set.amounts("a").balance()).isEqualTo(HUNDRED);
    set.transfer(
        "a", "b", BigInteger.valueOf(5000), false, "USD", 100, false, BigDecimal.ZERO, false, true);
    assertThat(set.amounts("a").balance()).isEqualTo(BigInteger.valueOf(5000));
  }

  // D-1, D-15: a virtual balance takes the first transaction's precision; a mismatch is refused.
  @Test
  void currencyAndPrecisionAreCheckedAndFixedByTheFirstMovement() {
    PreviewBalances set = new PreviewBalances();
    set.add(Snapshot.virtual("@World", "USD"), PreviewBalances.SOURCE);
    set.add(Snapshot.virtual("@x", "USD"), PreviewBalances.DESTINATION);
    set.transfer(
        "@World", "@x", BigInteger.ONE, false, "USD", 100, true, BigDecimal.ZERO, true, true);
    assertThatThrownBy(() -> set.check("@x", "USD", 1000))
        .isInstanceOf(ValidationException.class)
        .hasMessageContaining("precision mismatch");
    assertThatThrownBy(() -> set.check("@x", "EUR", 100)).hasMessageContaining("currency mismatch");
    assertThat(set.projection("@x").virtual()).isTrue();
  }

  @Test
  void oneRowOnBothSidesConflictsOnlyWhenTheRealWriteWould() {
    PreviewBalances set = funded(HUNDRED, BigInteger.ZERO);
    assertThatThrownBy(() ->
            set.transfer(
                "a", "a", BigInteger.ONE, false, "USD", 100, true, BigDecimal.ZERO, false, true))
        .isInstanceOfSatisfying(
            LedgerException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.GEN_CONFLICT));
    set.transfer("a", "a", BigInteger.ONE, false, "USD", 100, true, BigDecimal.ZERO, false, false);
    assertThat(set.amounts("a").balance()).isEqualTo(HUNDRED);
  }

  // IF-3, IF-4: commit and void move the inflight sums; more than is held is refused.
  @Test
  void commitAndReleaseMoveTheInflightSums() {
    PreviewBalances set = funded(HUNDRED, BigInteger.ZERO);
    transfer(set, 4000, true);
    set.commit("a", "b", BigInteger.valueOf(1000));
    set.release("a", "b", BigInteger.valueOf(3000));
    assertThat(set.amounts("a").inflightDebitBalance()).isZero();
    assertThat(set.amounts("a").debitBalance()).isEqualTo(BigInteger.valueOf(1000));
    assertThat(set.amounts("b").creditBalance()).isEqualTo(BigInteger.valueOf(1000));
    assertThatThrownBy(() -> set.commit("a", "b", BigInteger.ONE))
        .isInstanceOf(ValidationException.class);
    assertThat(set.unchanged()).allMatch(p -> p.current().equals(p.resulting()));
    assertThatThrownBy(() -> set.amounts("zzz")).isInstanceOf(IllegalStateException.class);
  }

  @Test
  void rejectionsCarryTheRealCodeAndAReason() {
    var overdraft =
        TransactionPreview.Rejection.of(
            new ValidationException(
                ErrorCode.TXN_INSUFFICIENT_FUNDS, FundsCheck.OVERDRAFT_LIMIT_EXCEEDED));
    assertThat(overdraft.reason()).isEqualTo("overdraft_limit");
    var funds =
        TransactionPreview.Rejection.of(
            new ValidationException(
                ErrorCode.TXN_INSUFFICIENT_FUNDS, FundsCheck.INSUFFICIENT_FUNDS));
    assertThat(funds.reason()).isEqualTo("insufficient_funds");
    var distribution =
        TransactionPreview.Rejection.of(
            new ValidationException(ErrorCode.TXN_INVALID_DISTRIBUTION, "x"));
    assertThat(distribution.reason()).isEqualTo("invalid_distribution");
    assertThat(distribution.message()).isEqualTo("x");
  }

  private static PreviewBalances funded(BigInteger balance, BigInteger queuedDebit) {
    PreviewBalances set = new PreviewBalances();
    set.add(
        new Snapshot(
            "a",
            "USD",
            100L,
            new BalanceAmounts(balance, BigInteger.ZERO, BigInteger.ZERO, BigInteger.ZERO),
            queuedDebit,
            false),
        PreviewBalances.SOURCE);
    set.add(
        new Snapshot("b", "USD", null, BalanceAmounts.EMPTY, BigInteger.ZERO, false),
        PreviewBalances.DESTINATION);
    set.add(Snapshot.virtual("a", "USD"), PreviewBalances.DESTINATION);
    return set;
  }

  private static void transfer(PreviewBalances set, long amount, boolean inflight) {
    set.transfer(
        "a",
        "b",
        BigInteger.valueOf(amount),
        inflight,
        "USD",
        100,
        false,
        BigDecimal.ZERO,
        true,
        true);
  }
}
