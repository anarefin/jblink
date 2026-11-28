package com.jblink.ledger.web.dto.response;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Instant;
import org.jspecify.annotations.Nullable;

/**
 * A balance monitor (05 §4, Jblink {@code model.BalanceMonitor}, in its field order). {@code
 * call_back_url} has no field here: it is stored but never serialized (01 §3.5). {@code
 * description} and {@code condition_state} are Jblink's {@code omitempty} fields; {@code
 * condition_state} is shown for edge monitors only.
 */
public record BalanceMonitorResponse(
    String monitorId,
    String balanceId,
    @JsonInclude(JsonInclude.Include.NON_EMPTY) @Nullable String description,
    Instant createdAt,
    Condition condition,
    String trigger,
    @JsonInclude(JsonInclude.Include.NON_NULL) @Nullable Boolean conditionState) {

  /** Amounts are JSON numbers (API-4). */
  public record Condition(
      BigDecimal value, long precision, BigInteger preciseValue, String field, String operator) {}
}
