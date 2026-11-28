package com.jblink.ledger.web.mapper;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.ValidationException;
import com.jblink.ledger.common.util.Money;
import com.jblink.ledger.service.model.InflightAction;
import com.jblink.ledger.service.model.InflightActionRequest;
import com.jblink.ledger.web.dto.request.InflightUpdateRequest;
import com.jblink.ledger.web.validation.RecordTransactionValidator;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/**
 * Validates and maps an inflight action as Blnk's {@code UpdateInflightStatus} does ({@code
 * api/transactions.go:471}), with its messages, and turns it into the service request:
 *
 * <ul>
 *   <li>{@code status} must be {@code commit} or {@code void}: {@code TXN_INVALID_STATUS_ACTION}
 *       (IF-6);
 *   <li>both amounts pass {@link Money#isBounded} before anything reads their digits;
 *   <li>an explicit {@code precise_amount} must be a positive integer, for a void too: {@code
 *       TXN_INVALID_AMOUNT} "precise_amount must be positive" (IF-2);
 *   <li>{@code amount} must not be negative; {@code 0} means the full remainder, as Go's zero
 *       value.
 * </ul>
 */
public final class InflightMapper {

  static final String BAD_STATUS = "status not supported. use either commit or void";
  static final String NOT_POSITIVE = "precise_amount must be positive";

  private InflightMapper() {}

  public static InflightActionRequest toModel(String transactionId, InflightUpdateRequest r) {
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
    BigInteger preciseAmount = null;
    if (precise != null) {
      if (precise.signum() <= 0) {
        throw invalid(NOT_POSITIVE);
      }
      BigDecimal trimmed = precise.stripTrailingZeros();
      if (trimmed.scale() > 0) {
        throw invalid("precise_amount must be an integer");
      }
      if (Money.integerDigits(precise) > Money.MAX_INTEGER_DIGITS) {
        throw invalid("precise_amount" + RecordTransactionValidator.OUT_OF_RANGE);
      }
      preciseAmount = trimmed.toBigIntegerExact();
    }
    if (amount != null && amount.signum() < 0) {
      throw invalid("commit amount cannot be negative");
    }
    return new InflightActionRequest(
        transactionId,
        action,
        amount == null || amount.signum() == 0 ? null : amount,
        preciseAmount,
        blankToNull(r.reference()),
        Boolean.TRUE.equals(r.skipQueue()));
  }

  private static ValidationException invalid(String message) {
    return new ValidationException(ErrorCode.TXN_INVALID_AMOUNT, message);
  }

  private static @Nullable String blankToNull(@Nullable String value) {
    return value == null || value.isBlank() ? null : value;
  }
}
