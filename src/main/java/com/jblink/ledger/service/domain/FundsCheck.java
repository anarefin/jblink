package com.jblink.ledger.service.domain;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.ValidationException;
import com.jblink.ledger.common.util.Money;
import java.math.BigDecimal;
import java.math.BigInteger;
import org.jspecify.annotations.Nullable;

/**
 * The funds and overdraft check against the source balance (03 §6), a port of Jblink {@code
 * canProcessTransaction} ({@code model/model.go:160}). Indicator sources such as {@code @World} get
 * no special treatment.
 */
public final class FundsCheck {

  /** 06 §4. */
  public static final String INSUFFICIENT_FUNDS = "insufficient funds in source balance";

  /** 06 §4 wording (ruling 6), not 03 §6's. */
  public static final String OVERDRAFT_LIMIT_EXCEEDED = "transaction exceeds overdraft limit";

  private FundsCheck() {}

  /**
   * The lowest available amount ({@code balance - inflight_debit_balance}, minor units) the source
   * may reach under {@link #check}'s rule, as declared to the database floor guard (D-107): {@code
   * null} for no floor (overdraft allowed without a limit), {@code -limit} for a positive limit,
   * else 0.
   */
  public static @Nullable BigInteger floor(
      boolean allowOverdraft, BigDecimal overdraftLimit, long precision) {
    if (allowOverdraft && overdraftLimit.signum() == 0) {
      return null;
    }
    if (overdraftLimit.signum() > 0) {
      return Money.preciseAmount(overdraftLimit, precision).negate();
    }
    return BigInteger.ZERO;
  }

  /**
   * The error {@link #check} would have thrown when the database floor guard refused a debit whose
   * declared floor was {@code floor} (D-107).
   */
  public static ValidationException floorViolated(@Nullable BigInteger floor) {
    return new ValidationException(
        ErrorCode.TXN_INSUFFICIENT_FUNDS,
        floor != null && floor.signum() < 0 ? OVERDRAFT_LIMIT_EXCEEDED : INSUFFICIENT_FUNDS);
  }

  /**
   * Passes or throws {@code TXN_INSUFFICIENT_FUNDS}.
   *
   * @param queuedDebit the source's {@code queued_debit} (03 §9) to subtract, or zero; ticket 16
   *     supplies it on the sync path (D-14)
   * @param overdraftLimit in major units (AM-8); a positive limit applies even when {@code
   *     allowOverdraft} is false
   */
  public static void check(
      BigInteger balance,
      BigInteger inflightDebitBalance,
      BigInteger queuedDebit,
      BigInteger amount,
      boolean allowOverdraft,
      BigDecimal overdraftLimit,
      long precision) {
    if (allowOverdraft && overdraftLimit.signum() == 0) {
      return;
    }
    BigInteger available = balance.subtract(inflightDebitBalance).subtract(queuedDebit);
    if (available.compareTo(amount) >= 0) {
      return;
    }
    if (overdraftLimit.signum() > 0) {
      BigInteger limit = Money.preciseAmount(overdraftLimit, precision);
      if (available.subtract(amount).compareTo(limit.negate()) >= 0) {
        return;
      }
      throw new ValidationException(ErrorCode.TXN_INSUFFICIENT_FUNDS, OVERDRAFT_LIMIT_EXCEEDED);
    }
    throw new ValidationException(ErrorCode.TXN_INSUFFICIENT_FUNDS, INSUFFICIENT_FUNDS);
  }
}
