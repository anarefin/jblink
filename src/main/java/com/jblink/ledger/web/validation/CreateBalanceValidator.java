package com.jblink.ledger.web.validation;

import com.jblink.ledger.common.util.Money;
import com.jblink.ledger.service.model.NewBalance;
import com.jblink.ledger.web.dto.request.CreateBalanceRequest;
import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;
import java.math.BigDecimal;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * Checks {@link ValidCreateBalance}: Jblink's messages (`api/model/model.go:244`), plus the D-15
 * precision rule. Values are judged after the same trimming {@link
 * com.jblink.ledger.web.mapper.BalanceMapper} applies.
 */
public class CreateBalanceValidator
    implements ConstraintValidator<ValidCreateBalance, CreateBalanceRequest> {

  /** The general ledger's public id (02 §2.2). */
  public static final String GENERAL_LEDGER_ID = "general_ledger_id";

  /** The message for a removed balance field (D-16, D-102.2). */
  static final String UNKNOWN_PARAMETER = "unknown parameter: fund lineage was removed";

  /** The message for {@code identity_id} (D-16, D-105.1). */
  static final String UNKNOWN_IDENTITY_PARAMETER = "unknown parameter: identities were removed";

  /** The documented 400 for a bad {@code hot.shard_count} (D-114). */
  public static final String SHARD_COUNT_MESSAGE = "hot.shard_count must be one of 8, 16, 32, 64";

  private static final Pattern INDICATOR = Pattern.compile("^@\\S+$");
  private static final BigDecimal MAX_PRECISION = BigDecimal.valueOf(Long.MAX_VALUE);

  @Override
  public boolean isValid(
      @Nullable CreateBalanceRequest request, ConstraintValidatorContext context) {
    if (request == null) {
      return true;
    }
    context.disableDefaultConstraintViolation();
    boolean valid = true;

    BigDecimal precision = request.precision();
    if (precision != null && !isNonNegativeInteger(precision)) {
      valid = reject(context, "precision", "precision must be a positive integer");
    }

    String indicator = trimToNull(request.indicator());
    if (indicator != null) {
      if (!GENERAL_LEDGER_ID.equals(request.ledgerId())) {
        valid =
            reject(
                context,
                "indicator",
                "indicator is only allowed for General Ledger balances"
                    + " (ledger_id = general_ledger_id)");
      } else if (!INDICATOR.matcher(indicator).matches()) {
        valid =
            reject(
                context,
                "indicator",
                "indicator must start with '@' and contain no whitespace (e.g. '@cash')");
      }
    }

    // D-102.2: fund lineage is removed, so its fields are unknown parameters (D-16).
    if (request.trackFundLineage() != null) {
      valid = reject(context, "trackFundLineage", UNKNOWN_PARAMETER);
    }
    if (request.allocationStrategy() != null) {
      valid = reject(context, "allocationStrategy", UNKNOWN_PARAMETER);
    }
    // D-105.1: identities are removed, so identity_id is an unknown parameter too.
    if (request.identityId() != null) {
      valid = reject(context, "identityId", UNKNOWN_IDENTITY_PARAMETER);
    }

    CreateBalanceRequest.Hot hot = request.hot();
    if (hot != null && hot.shardCount() != null && shardCount(hot.shardCount()) == null) {
      valid = reject(context, "hot", SHARD_COUNT_MESSAGE);
    }
    return valid;
  }

  /**
   * {@code shardCount} as one of {@link NewBalance#SHARD_COUNTS}, or {@code null} when it is not
   * one of them (judged after the {@link Money#isBounded} magnitude guard).
   */
  public static @Nullable Integer shardCount(BigDecimal shardCount) {
    if (!Money.isBounded(shardCount) || shardCount.stripTrailingZeros().scale() > 0) {
      return null;
    }
    BigDecimal whole = shardCount.stripTrailingZeros();
    for (int allowed : NewBalance.SHARD_COUNTS) {
      if (whole.compareTo(BigDecimal.valueOf(allowed)) == 0) {
        return allowed;
      }
    }
    return null;
  }

  public static @Nullable String trimToNull(@Nullable String value) {
    if (value == null) {
      return null;
    }
    String trimmed = value.strip();
    return trimmed.isEmpty() ? null : trimmed;
  }

  /**
   * 0 means unset (AM-2); anything else must be a whole number that fits a BIGINT, judged after the
   * {@link Money#isBounded} magnitude guard.
   */
  private static boolean isNonNegativeInteger(BigDecimal value) {
    return Money.isBounded(value)
        && value.signum() >= 0
        && value.stripTrailingZeros().scale() <= 0
        && value.compareTo(MAX_PRECISION) <= 0;
  }

  private static boolean reject(ConstraintValidatorContext context, String field, String message) {
    context
        .buildConstraintViolationWithTemplate(escape(message))
        .addPropertyNode(field)
        .addConstraintViolation();
    return false;
  }

  /** Message templates treat braces and {@code $} specially; these messages are literal. */
  private static String escape(String message) {
    return message
        .replace("\\", "\\\\")
        .replace("{", "\\{")
        .replace("}", "\\}")
        .replace("$", "\\$");
  }
}
