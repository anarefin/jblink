package com.jblink.ledger.web.validation;

import com.jblink.ledger.common.util.Money;
import com.jblink.ledger.service.domain.MonitorConditions;
import com.jblink.ledger.web.dto.request.CreateBalanceMonitorRequest;
import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;
import java.math.BigDecimal;
import org.jspecify.annotations.Nullable;

/**
 * Checks {@link ValidCreateBalanceMonitor} with Jblink's (ozzo-validation) messages ({@code
 * api/model/model.go:275-310}): {@code balance_id} and {@code condition} are required; {@code
 * field} and {@code operator} must be known; {@code precision} is required and a positive integer
 * (this service's column is a BIGINT scale factor, D-15); {@code value} may be 0; an unknown {@code
 * trigger} is refused. Magnitudes are checked with {@link Money#isBounded} before any arithmetic.
 */
public class CreateBalanceMonitorValidator
    implements ConstraintValidator<ValidCreateBalanceMonitor, CreateBalanceMonitorRequest> {

  static final String BLANK = "cannot be blank";
  static final String INVALID = "must be a valid value";
  private static final BigDecimal MAX_PRECISION = BigDecimal.valueOf(Long.MAX_VALUE);

  @Override
  public boolean isValid(
      @Nullable CreateBalanceMonitorRequest request, ConstraintValidatorContext context) {
    if (request == null) {
      return true;
    }
    context.disableDefaultConstraintViolation();
    boolean valid = true;
    if (isBlank(request.balanceId())) {
      valid = reject(context, "balanceId", BLANK);
    }
    CreateBalanceMonitorRequest.Condition c = request.condition();
    if (c == null) {
      valid = reject(context, "condition", BLANK);
    } else {
      if (isBlank(c.field())) {
        valid = reject(context, "condition.field", BLANK);
      } else if (!MonitorConditions.isField(c.field())) {
        valid = reject(context, "condition.field", INVALID);
      }
      if (isBlank(c.operator())) {
        valid = reject(context, "condition.operator", BLANK);
      } else if (!MonitorConditions.isOperator(c.operator())) {
        valid = reject(context, "condition.operator", INVALID);
      }
      BigDecimal precision = c.precision();
      if (precision == null || (Money.isBounded(precision) && precision.signum() == 0)) {
        valid = reject(context, "condition.precision", BLANK);
      } else if (!isPositiveInteger(precision)) {
        valid = reject(context, "condition.precision", "precision must be a positive integer");
      }
      BigDecimal value = c.value();
      if (value != null && !isBoundedThreshold(value)) {
        valid = reject(context, "condition.value", "value is out of range");
      }
    }
    String trigger = request.trigger();
    if (trigger != null && !trigger.isEmpty()) {
      try {
        MonitorConditions.trigger(trigger);
      } catch (IllegalArgumentException e) {
        valid = reject(context, "trigger", MonitorConditions.TRIGGER_MESSAGE);
      }
    }
    return valid;
  }

  /** At most 15 whole digits (AM-6), judged on the bounded value only; also used for PUT. */
  public static boolean isBoundedThreshold(BigDecimal value) {
    return Money.isBounded(value) && Money.integerDigits(value) <= Money.MAX_SIGNIFICANT_DIGITS;
  }

  /** A whole scale factor of at least 1 that fits a BIGINT; also used for PUT. */
  public static boolean isPositiveInteger(BigDecimal value) {
    return Money.isBounded(value)
        && value.signum() > 0
        && value.stripTrailingZeros().scale() <= 0
        && value.compareTo(MAX_PRECISION) <= 0;
  }

  private static boolean isBlank(@Nullable String s) {
    return s == null || s.isBlank();
  }

  private static boolean reject(ConstraintValidatorContext context, String field, String message) {
    context
        .buildConstraintViolationWithTemplate(
            message
                .replace("\\", "\\\\")
                .replace("{", "\\{")
                .replace("}", "\\}")
                .replace("$", "\\$"))
        .addPropertyNode(field)
        .addConstraintViolation();
    return false;
  }
}
