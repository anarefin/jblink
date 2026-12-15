package com.jblink.ledger.web.dto.request;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.web.validation.ValidCreateBalanceMonitor;
import com.jblink.ledger.web.validation.ValidationEnvelope;
import java.math.BigDecimal;
import org.jspecify.annotations.Nullable;

/**
 * {@code POST /balance-monitors} (05 §4; Jblink {@code api/model.CreateBalanceMonitor}). Numbers
 * are read as decimals so the threshold is never a binary float (08 §3). Failures use Jblink's
 * legacy {@code errors} key with {@code GEN_VALIDATION_ERROR} (Jblink {@code ErrGenValidation}).
 */
@ValidationEnvelope(code = ErrorCode.GEN_VALIDATION_ERROR, legacyErrorsKey = true)
@ValidCreateBalanceMonitor
public record CreateBalanceMonitorRequest(
    @Nullable String balanceId,
    @Nullable Condition condition,
    @Nullable String callBackUrl,
    @Nullable String description,
    @Nullable String trigger) {

  /** {@code {field, operator, value, precision}}; {@code value} may be 0 (or absent, meaning 0). */
  public record Condition(
      @Nullable String field,
      @Nullable String operator,
      @Nullable BigDecimal value,
      @Nullable BigDecimal precision) {}

  /** Never logs {@code call_back_url}. */
  @Override
  public String toString() {
    return "CreateBalanceMonitorRequest[balanceId=" + balanceId + "]";
  }
}
