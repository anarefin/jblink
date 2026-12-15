package com.jblink.ledger.service.domain;

import com.jblink.ledger.common.exception.ConflictException;
import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.ValidationException;
import com.jblink.ledger.common.util.Money;
import java.math.BigInteger;
import org.jspecify.annotations.Nullable;

/**
 * The commit and void math of an inflight hold (03 §7 IF-2..IF-4), a port of Jblink {@code
 * transaction_inflight.go} ({@code validateAndUpdateAmount}, {@code calculateRemainingAmount}) and
 * {@code model/model.go:216-286} ({@code CommitInflightDebit}/{@code Credit}, {@code
 * RollbackInflightDebit}/{@code Credit}). Pure: no Spring, JPA or Redis.
 */
public final class InflightSettlement {

  public static final String ALREADY_COMMITTED = "cannot commit. Transaction already committed";
  public static final String VOID_ALREADY_COMMITTED = "cannot void. Transaction already committed";
  public static final String ALREADY_VOIDED = "transaction has already been voided";
  public static final String NOT_INFLIGHT = "transaction is not in inflight status";
  public static final String NOT_POSITIVE = "commit amount must be positive";

  private InflightSettlement() {}

  /**
   * What one leg's action moves (IF-2..IF-4): a voided leg settles nothing more, a commit takes
   * {@link #commitAmount}, a void {@link #voidAmount}. Shared by the writer and the dry run.
   *
   * @param commit {@code true} to commit, {@code false} to void
   * @throws ConflictException {@code TXN_ALREADY_VOIDED} when the leg is voided
   */
  public static BigInteger settleAmount(
      boolean commit,
      boolean voided,
      BigInteger preciseAmount,
      BigInteger remaining,
      @Nullable BigInteger requested,
      String currency,
      long precision) {
    if (voided) {
      throw new ConflictException(ErrorCode.TXN_ALREADY_VOIDED, ALREADY_VOIDED);
    }
    return commit
        ? commitAmount(preciseAmount, remaining, requested, currency, precision)
        : voidAmount(remaining);
  }

  /** IF-2: {@code remaining = precise_amount − Σ(APPLIED children)}. */
  public static BigInteger remaining(BigInteger preciseAmount, BigInteger committed) {
    return preciseAmount.subtract(committed);
  }

  /**
   * IF-2: what a commit moves. {@code requested} {@code null} means the full remainder; {@code
   * original} is the hold's {@code precise_amount}.
   *
   * @throws ConflictException {@code TXN_ALREADY_COMMITTED} when nothing remains
   * @throws ValidationException {@code TXN_INVALID_AMOUNT} for a non-positive request, {@code
   *     TXN_COMMIT_AMOUNT_EXCEEDED} when it is more than the remainder
   */
  public static BigInteger commitAmount(
      BigInteger original,
      BigInteger remaining,
      @Nullable BigInteger requested,
      String currency,
      long precision) {
    if (remaining.signum() <= 0) {
      throw new ConflictException(ErrorCode.TXN_ALREADY_COMMITTED, ALREADY_COMMITTED);
    }
    if (requested == null) {
      return remaining;
    }
    if (requested.signum() <= 0) {
      throw new ValidationException(ErrorCode.TXN_INVALID_AMOUNT, NOT_POSITIVE);
    }
    if (requested.compareTo(original) > 0) {
      throw new ValidationException(
          ErrorCode.TXN_COMMIT_AMOUNT_EXCEEDED,
          "cannot commit more than the original transaction amount. Original: %s%s, Requested: %s%s"
              .formatted(
                  currency,
                  Money.amountString(original, precision),
                  currency,
                  Money.amountString(requested, precision)));
    }
    if (requested.compareTo(remaining) > 0) {
      throw new ValidationException(
          ErrorCode.TXN_COMMIT_AMOUNT_EXCEEDED,
          "cannot commit more than the remaining amount. Available: %s%s, Requested: %s%s"
              .formatted(
                  currency,
                  Money.amountString(remaining, precision),
                  currency,
                  Money.amountString(requested, precision)));
    }
    return requested;
  }

  /**
   * IF-4: what a void releases, the whole remainder.
   *
   * @throws ConflictException {@code TXN_ALREADY_COMMITTED} when nothing remains
   */
  public static BigInteger voidAmount(BigInteger remaining) {
    if (remaining.signum() <= 0) {
      throw new ConflictException(ErrorCode.TXN_ALREADY_COMMITTED, VOID_ALREADY_COMMITTED);
    }
    return remaining;
  }

  /** IF-3, source side: {@code inflight_debit −= x; debit += x}. */
  public static BalanceAmounts commitDebit(BalanceAmounts b, BigInteger x) {
    requireInflight("debit", b.inflightDebitBalance(), x);
    return new BalanceAmounts(
        b.creditBalance(),
        b.debitBalance().add(x),
        b.inflightCreditBalance(),
        b.inflightDebitBalance().subtract(x));
  }

  /** IF-3, destination side: {@code inflight_credit −= x; credit += x}. */
  public static BalanceAmounts commitCredit(BalanceAmounts b, BigInteger x) {
    requireInflight("credit", b.inflightCreditBalance(), x);
    return new BalanceAmounts(
        b.creditBalance().add(x),
        b.debitBalance(),
        b.inflightCreditBalance().subtract(x),
        b.inflightDebitBalance());
  }

  /** IF-4, source side: {@code inflight_debit −= r}. */
  public static BalanceAmounts releaseDebit(BalanceAmounts b, BigInteger r) {
    requireInflight("debit", b.inflightDebitBalance(), r);
    return new BalanceAmounts(
        b.creditBalance(),
        b.debitBalance(),
        b.inflightCreditBalance(),
        b.inflightDebitBalance().subtract(r));
  }

  /** IF-4, destination side: {@code inflight_credit −= r}. */
  public static BalanceAmounts releaseCredit(BalanceAmounts b, BigInteger r) {
    requireInflight("credit", b.inflightCreditBalance(), r);
    return new BalanceAmounts(
        b.creditBalance(),
        b.debitBalance(),
        b.inflightCreditBalance().subtract(r),
        b.inflightDebitBalance());
  }

  private static void requireInflight(String side, BigInteger held, BigInteger amount) {
    if (amount.signum() <= 0) {
      throw new IllegalArgumentException("a settled amount is always positive");
    }
    if (held.compareTo(amount) < 0) {
      throw new ValidationException(
          ErrorCode.TXN_INSUFFICIENT_FUNDS,
          "insufficient inflight %s balance: have %s, need %s".formatted(side, held, amount));
    }
  }
}
