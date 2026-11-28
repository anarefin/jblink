package com.jblink.ledger.service.domain;

import java.math.BigInteger;

/**
 * The amounts of one balance in minor units (01 §3.2), and how a transaction moves them (03 §4 step
 * 8, a port of Jblink {@code model/model.go} {@code addCredit}/{@code addDebit}/{@code
 * computeBalance}). Values are immutable; the derived {@code balance} and {@code inflight_balance}
 * are always recomputed, so BAL-1 and BAL-2 hold by construction.
 */
public record BalanceAmounts(
    BigInteger creditBalance,
    BigInteger debitBalance,
    BigInteger inflightCreditBalance,
    BigInteger inflightDebitBalance) {

  public static final BalanceAmounts EMPTY =
      new BalanceAmounts(BigInteger.ZERO, BigInteger.ZERO, BigInteger.ZERO, BigInteger.ZERO);

  /** BAL-1. */
  public BigInteger balance() {
    return creditBalance.subtract(debitBalance);
  }

  /** BAL-2. */
  public BigInteger inflightBalance() {
    return inflightCreditBalance.subtract(inflightDebitBalance);
  }

  /** The source side: {@code debit_balance += amount}, or the inflight debit when held. */
  public BalanceAmounts debit(BigInteger amount, boolean inflight) {
    nonNegative(amount);
    return inflight
        ? new BalanceAmounts(
            creditBalance, debitBalance, inflightCreditBalance, inflightDebitBalance.add(amount))
        : new BalanceAmounts(
            creditBalance, debitBalance.add(amount), inflightCreditBalance, inflightDebitBalance);
  }

  /** The destination side: {@code credit_balance += amount}, or the inflight credit when held. */
  public BalanceAmounts credit(BigInteger amount, boolean inflight) {
    nonNegative(amount);
    return inflight
        ? new BalanceAmounts(
            creditBalance, debitBalance, inflightCreditBalance.add(amount), inflightDebitBalance)
        : new BalanceAmounts(
            creditBalance.add(amount), debitBalance, inflightCreditBalance, inflightDebitBalance);
  }

  private static void nonNegative(BigInteger amount) {
    if (amount.signum() < 0) {
      throw new IllegalArgumentException("a transaction amount is never negative");
    }
  }
}
