package com.jblink.ledger.web.validation;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.ValidationException;
import com.jblink.ledger.common.util.Money;
import com.jblink.ledger.service.model.InflightAction;
import com.jblink.ledger.web.dto.request.InflightUpdateRequest;
import java.math.BigDecimal;
import java.util.Optional;

/**
 * Validates an inflight action as Jblink's {@code UpdateInflightStatus} does ({@code
 * api/transactions.go:471}), with its messages:
 *
 * <ul>
 *   <li>{@code status} must be {@code commit} or {@code void}: {@code TXN_INVALID_STATUS_ACTION}
 *       (IF-6);
 *   <li>both amounts pass {@link Money#isBounded} before anything reads their digits;
 *   <li>an explicit {@code precise_amount} must be a positive integer of at most {@link
 *       Money#MAX_INTEGER_DIGITS} digits, for a void too: {@code TXN_INVALID_AMOUNT} (IF-2);
 *   <li>{@code amount} must not be negative; {@code 0} means the full remainder, as Go's zero
 *       value.
 * </ul>
 */
public final class InflightUpdateValidator {

  static final String BAD_STATUS = "status not supported. use either commit or void";
  static final String NOT_POSITIVE = "precise_amount must be positive";

  private InflightUpdateValidator() {}

  /**
   * The request's action, once every rule holds.
   *
   * @throws ValidationException with Jblink's code and message for the first rule that fails
   */
  public static InflightAction validate(InflightUpdateRequest r) {
    String status = r.status();
    InflightAction action =
        (status == null ? Optional.<InflightAction>empty() : InflightAction.fromWire(status))
            .orElseThrow(
                () -> new ValidationException(ErrorCode.TXN_INVALID_STATUS_ACTION, BAD_STATUS));
    BigDecimal amount = r.amount();
    BigDecimal precise = r.preciseAmount();
    if (amount != null && !Money.isBounded(amount)) {
      throw invalid("amount" + RecordTransactionValidator.OUT_OF_RANGE);
    }
    if (precise != null && !Money.isBounded(precise)) {
      throw invalid("precise_amount" + RecordTransactionValidator.OUT_OF_RANGE);
    }
    if (precise != null) {
      if (precise.signum() <= 0) {
        throw invalid(NOT_POSITIVE);
      }
      if (precise.stripTrailingZeros().scale() > 0) {
        throw invalid("precise_amount must be an integer");
      }
      if (!Money.isPreciseInteger(precise)) {
        throw invalid("precise_amount" + RecordTransactionValidator.OUT_OF_RANGE);
      }
    }
    if (amount != null && amount.signum() < 0) {
      throw invalid("commit amount cannot be negative");
    }
    return action;
  }

  private static ValidationException invalid(String message) {
    return new ValidationException(ErrorCode.TXN_INVALID_AMOUNT, message);
  }
}
