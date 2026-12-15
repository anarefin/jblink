package com.jblink.ledger.service.domain;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.ValidationException;
import org.jspecify.annotations.Nullable;

/**
 * The currency (D-1) and precision (D-15) checks of a transaction against one of its balances (03
 * §4 step 6), shared by the write paths and the dry-run projection so both refuse alike.
 */
public final class BalanceChecks {

  private BalanceChecks() {}

  /**
   * Passes or throws {@code TXN_VALIDATION_ERROR}.
   *
   * @param fixedPrecision the balance's precision, {@code null} until its first transaction fixes
   *     it
   */
  public static void currencyAndPrecision(
      String currency,
      long precision,
      String balanceId,
      String balanceCurrency,
      @Nullable Long fixedPrecision) {
    if (!currency.equals(balanceCurrency)) {
      throw new ValidationException(
          ErrorCode.TXN_VALIDATION_ERROR,
          "currency mismatch: transaction currency %s does not match balance %s currency %s"
              .formatted(currency, balanceId, balanceCurrency));
    }
    if (fixedPrecision != null && fixedPrecision != precision) {
      throw new ValidationException(
          ErrorCode.TXN_VALIDATION_ERROR,
          "precision mismatch: transaction precision %d does not match balance %s precision %d"
              .formatted(precision, balanceId, fixedPrecision));
    }
  }
}
