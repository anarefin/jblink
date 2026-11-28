package com.jblink.ledger.web.mapper;

import com.jblink.ledger.common.util.Money;
import com.jblink.ledger.service.model.InflightAction;
import com.jblink.ledger.service.model.InflightActionRequest;
import com.jblink.ledger.web.dto.request.InflightUpdateRequest;
import com.jblink.ledger.web.validation.InflightUpdateValidator;
import java.math.BigDecimal;
import org.jspecify.annotations.Nullable;

/**
 * Turns an inflight action into the service request once {@link InflightUpdateValidator} has passed
 * it (Jblink {@code UpdateInflightStatus}); an {@code amount} of {@code 0} means the full
 * remainder, as Go's zero value.
 */
public final class InflightMapper {

  private InflightMapper() {}

  /**
   * The service request for {@code r} on {@code transactionId}.
   *
   * @throws com.jblink.ledger.common.exception.ValidationException when the request is invalid
   */
  public static InflightActionRequest toModel(String transactionId, InflightUpdateRequest r) {
    InflightAction action = InflightUpdateValidator.validate(r);
    BigDecimal amount = r.amount();
    BigDecimal precise = r.preciseAmount();
    return new InflightActionRequest(
        transactionId,
        action,
        amount == null || amount.signum() == 0 ? null : amount,
        precise == null ? null : Money.preciseInteger(precise),
        blankToNull(r.reference()),
        Boolean.TRUE.equals(r.skipQueue()));
  }

  private static @Nullable String blankToNull(@Nullable String value) {
    return value == null || value.isBlank() ? null : value;
  }
}
