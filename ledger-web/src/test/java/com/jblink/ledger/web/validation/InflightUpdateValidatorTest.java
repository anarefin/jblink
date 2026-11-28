package com.jblink.ledger.web.validation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.ValidationException;
import com.jblink.ledger.service.model.InflightAction;
import com.jblink.ledger.web.dto.request.InflightUpdateRequest;
import java.math.BigDecimal;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** IF-2, IF-6 (Jblink {@code UpdateInflightStatus}): the action's rules and messages. */
class InflightUpdateValidatorTest {

  @ParameterizedTest(name = "{0} amount={1} precise={2}")
  @CsvSource(
      nullValues = "null",
      value = {
        "bogus, null, null, TXN_INVALID_STATUS_ACTION, status not supported",
        "commit, null, 0, TXN_INVALID_AMOUNT, precise_amount must be positive",
        "void, null, -5, TXN_INVALID_AMOUNT, precise_amount must be positive",
        "commit, null, 1.5, TXN_INVALID_AMOUNT, precise_amount must be an integer",
        "commit, null, 1e78, TXN_INVALID_AMOUNT, precise_amount is outside the accepted range",
        "commit, null, 1e999999999, TXN_INVALID_AMOUNT, precise_amount is outside",
        "commit, 1e999999999, null, TXN_INVALID_AMOUNT, amount is outside",
        "commit, -1, null, TXN_INVALID_AMOUNT, commit amount cannot be negative"
      })
  void anInvalidActionIsRefusedWithJblinksMessage(
      String status,
      @Nullable String amount,
      @Nullable String precise,
      ErrorCode code,
      String message) {
    assertThatThrownBy(() -> InflightUpdateValidator.validate(request(status, amount, precise)))
        .isInstanceOfSatisfying(
            ValidationException.class, e -> assertThat(e.code()).isEqualTo(code))
        .hasMessageContaining(message);
  }

  @ParameterizedTest(name = "{0} amount={1} precise={2}")
  @CsvSource(
      nullValues = "null",
      value = {"commit, 0, null", "commit, 2.5, null", "commit, null, 1.5E+3", "void, null, null"})
  void aValidActionPasses(String status, @Nullable String amount, @Nullable String precise) {
    assertThat(InflightUpdateValidator.validate(request(status, amount, precise)))
        .isEqualTo(InflightAction.fromWire(status).orElseThrow());
  }

  private static InflightUpdateRequest request(
      String status, @Nullable String amount, @Nullable String precise) {
    return new InflightUpdateRequest(
        status,
        amount == null ? null : new BigDecimal(amount),
        precise == null ? null : new BigDecimal(precise),
        null,
        null,
        null);
  }
}
