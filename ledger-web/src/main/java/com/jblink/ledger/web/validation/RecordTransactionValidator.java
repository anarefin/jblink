package com.jblink.ledger.web.validation;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.util.Money;
import com.jblink.ledger.web.dto.request.DistributionRequest;
import com.jblink.ledger.web.dto.request.RecordTransactionRequest;
import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import org.hibernate.validator.constraintvalidation.HibernateConstraintValidatorContext;
import org.jspecify.annotations.Nullable;

/**
 * Checks {@link ValidRecordTransaction} with Jblink's messages ({@code api/model/model.go:227}).
 * The response code follows the most specific failure (Jblink {@code
 * handleRecordTransactionValidationError}, ticket 08): {@code TXN_PRECISION_NOT_INTEGER}, then
 * {@code TXN_INVALID_AMOUNT} (AM-3, AM-6, AM-7), then {@code TXN_INVALID_DISTRIBUTION} (a negative
 * split entry, ticket 10), else {@code TXN_VALIDATION_ERROR}. The chosen code travels as the
 * violations' dynamic payload, which {@code LedgerExceptionHandler} reads.
 */
public class RecordTransactionValidator
    implements ConstraintValidator<ValidRecordTransaction, RecordTransactionRequest> {

  static final String BLANK = "cannot be blank";
  static final String DATE_FORMAT =
      "please format the scheduled date as 'YYYY-MM-DDTHH:MM:SS+00:00'"
          + " (e.g., 2024-04-22T15:28:03+00:00)";

  public static final String OUT_OF_RANGE = " is outside the accepted range";

  private static final BigDecimal MAX_PRECISION = BigDecimal.valueOf(Long.MAX_VALUE);

  private record Violation(String field, String message, ErrorCode code) {}

  @Override
  public boolean isValid(
      @Nullable RecordTransactionRequest request, ConstraintValidatorContext context) {
    if (request == null) {
      return true;
    }
    List<Violation> violations = new ArrayList<>();
    amount(request, violations);
    precision(request.precision(), violations);
    overdraftLimit(request.overdraftLimit(), violations);
    required("currency", request.currency(), violations);
    required("reference", request.reference(), violations);
    required("description", request.description(), violations);
    endpoints(request, violations);
    date("effectiveDate", request.effectiveDate(), violations);
    date("scheduledFor", request.scheduledFor(), violations);
    date("inflightExpiryDate", request.inflightExpiryDate(), violations);
    date("inflightCommitDate", request.inflightCommitDate(), violations);
    if (violations.isEmpty()) {
      return true;
    }

    context.disableDefaultConstraintViolation();
    context
        .unwrap(HibernateConstraintValidatorContext.class)
        .withDynamicPayload(responseCode(violations));
    for (Violation v : violations) {
      context
          .buildConstraintViolationWithTemplate(escape(v.message()))
          .addPropertyNode(v.field())
          .addConstraintViolation();
    }
    return false;
  }

  /**
   * Jblink treats {@code amount: 0} as absent, as Go's zero value. Both decimals pass {@link
   * Money#isBounded} before anything reads their digits. With at most 15 significant digits an
   * amount has at most 15 whole digits, so {@code amount * precision} always fits {@code
   * precise_amount}.
   */
  private static void amount(RecordTransactionRequest request, List<Violation> violations) {
    BigDecimal amount = request.amount();
    boolean hasAmount = amount != null && amount.signum() != 0;
    BigDecimal precise = request.preciseAmount();
    String message = null;
    if (amount != null && !Money.isBounded(amount)) {
      message = "amount" + OUT_OF_RANGE;
    } else if (precise != null && !Money.isBounded(precise)) {
      message = "precise_amount" + OUT_OF_RANGE;
    } else if (hasAmount && precise != null) {
      message = "either amount or precise_amount should be provided, not both";
    } else if (!hasAmount && precise == null) {
      message = "either amount or precise_amount is required";
    } else if (precise != null) {
      if (precise.signum() == 0) {
        message = "precise_amount must be positive";
      } else if (precise.signum() < 0) {
        message = "precise_amount cannot be negative";
      } else if (!isInteger(precise)) {
        message = "precise_amount must be an integer";
      }
    } else if (amount != null) {
      if (amount.signum() < 0) {
        message = "amount cannot be negative";
      } else if (Money.significantDigits(amount) > Money.MAX_SIGNIFICANT_DIGITS) {
        message =
            "amount has more than 15 significant digits which may cause rounding errors;"
                + " use precise_amount instead";
      }
    }
    if (message != null) {
      violations.add(new Violation("amount", message, ErrorCode.TXN_INVALID_AMOUNT));
    }
  }

  private static void precision(@Nullable BigDecimal precision, List<Violation> violations) {
    if (precision == null) {
      return;
    }
    if (!Money.isBounded(precision)) {
      violations.add(
          new Violation(
              "precision", "precision" + OUT_OF_RANGE, ErrorCode.TXN_PRECISION_NOT_INTEGER));
    } else if (!isInteger(precision)) {
      violations.add(
          new Violation(
              "precision",
              "precision must be an integer value",
              ErrorCode.TXN_PRECISION_NOT_INTEGER));
    } else if (precision.signum() < 0) {
      violations.add(
          new Violation(
              "precision", "precision cannot be negative", ErrorCode.TXN_VALIDATION_ERROR));
    } else if (precision.compareTo(MAX_PRECISION) > 0) {
      violations.add(
          new Violation("precision", "precision is too large", ErrorCode.TXN_VALIDATION_ERROR));
    }
  }

  private static void overdraftLimit(@Nullable BigDecimal limit, List<Violation> violations) {
    if (limit != null && !Money.isBounded(limit)) {
      violations.add(
          new Violation(
              "overdraftLimit", "overdraft_limit" + OUT_OF_RANGE, ErrorCode.TXN_VALIDATION_ERROR));
    }
  }

  /**
   * TXN-2, SP-2 and SP-3 (Jblink {@code sourceOrSourcesValidation}, {@code
   * splitOnOneSideValidation}, {@code sameBalanceValidation}): source xor sources, destination xor
   * destinations, one split side only, and no balance on both sides, compared as sent.
   */
  private static void endpoints(RecordTransactionRequest request, List<Violation> violations) {
    String source = request.source();
    String destination = request.destination();
    List<DistributionRequest> sources = orEmpty(request.sources());
    List<DistributionRequest> destinations = orEmpty(request.destinations());
    if (isBlank(source) == sources.isEmpty()) {
      violations.add(
          new Violation(
              "source",
              "either source or sources is required, not both",
              ErrorCode.TXN_VALIDATION_ERROR));
    } else if (!sources.isEmpty() && !destinations.isEmpty()) {
      violations.add(
          new Violation(
              "source",
              "a transaction can split either sources or destinations, not both",
              ErrorCode.TXN_VALIDATION_ERROR));
    }
    if (isBlank(destination) == destinations.isEmpty()) {
      violations.add(
          new Violation(
              "destination",
              "either destination or destinations is required, not both",
              ErrorCode.TXN_VALIDATION_ERROR));
    } else if (sameBalance(source, destination, sources, destinations)) {
      violations.add(
          new Violation(
              "destination",
              "source and destination cannot be the same balance",
              ErrorCode.TXN_VALIDATION_ERROR));
    }
    notNegative("sources", sources, violations);
    notNegative("destinations", destinations, violations);
  }

  private static boolean sameBalance(
      @Nullable String source,
      @Nullable String destination,
      List<DistributionRequest> sources,
      List<DistributionRequest> destinations) {
    if (source != null && !source.isBlank()) {
      if (source.equals(destination)) {
        return true;
      }
      if (destinations.stream().anyMatch(d -> source.equals(d.identifier()))) {
        return true;
      }
    }
    return destination != null
        && !destination.isBlank()
        && sources.stream().anyMatch(d -> destination.equals(d.identifier()));
  }

  /**
   * Jblink {@code validateDistributionsNotNegative}: only the sign is read, so no digits are
   * expanded; values that do not parse are left to the allocation's format checks (03 §5).
   */
  private static void notNegative(
      String field, List<DistributionRequest> distributions, List<Violation> violations) {
    for (int i = 0; i < distributions.size(); i++) {
      DistributionRequest d = distributions.get(i);
      String distribution = d.distribution();
      String precise = d.preciseDistribution();
      String message = null;
      if (distribution != null && isNegative(withoutPercent(distribution))) {
        message = "distribution at index " + i + " cannot be negative";
      } else if (precise != null && isNegative(precise)) {
        message = "precise_distribution at index " + i + " cannot be negative";
      }
      if (message != null) {
        violations.add(new Violation(field, message, ErrorCode.TXN_INVALID_DISTRIBUTION));
        return;
      }
    }
  }

  private static String withoutPercent(String value) {
    return value.endsWith("%") ? value.substring(0, value.length() - 1) : value;
  }

  private static boolean isNegative(String value) {
    try {
      return new BigDecimal(value).signum() < 0;
    } catch (NumberFormatException e) {
      return false;
    }
  }

  private static List<DistributionRequest> orEmpty(@Nullable List<DistributionRequest> list) {
    return list == null ? List.of() : list;
  }

  private static void required(String field, @Nullable String value, List<Violation> violations) {
    if (isBlank(value)) {
      violations.add(new Violation(field, BLANK, ErrorCode.TXN_VALIDATION_ERROR));
    }
  }

  private static void date(String field, @Nullable String value, List<Violation> violations) {
    if (value != null && !value.isEmpty() && parseDate(value) == null) {
      violations.add(new Violation(field, DATE_FORMAT, ErrorCode.TXN_VALIDATION_ERROR));
    }
  }

  /** RFC 3339 ({@code 2006-01-02T15:04:05Z07:00}), any offset; {@code null} if it is not one. */
  public static @Nullable OffsetDateTime parseDate(String value) {
    try {
      return OffsetDateTime.parse(value, DateTimeFormatter.ISO_OFFSET_DATE_TIME);
    } catch (DateTimeParseException e) {
      return null;
    }
  }

  private static ErrorCode responseCode(List<Violation> violations) {
    for (ErrorCode code :
        List.of(
            ErrorCode.TXN_PRECISION_NOT_INTEGER,
            ErrorCode.TXN_INVALID_AMOUNT,
            ErrorCode.TXN_INVALID_DISTRIBUTION)) {
      if (violations.stream().anyMatch(v -> v.code() == code)) {
        return code;
      }
    }
    return ErrorCode.TXN_VALIDATION_ERROR;
  }

  private static boolean isInteger(BigDecimal value) {
    return value.signum() == 0 || value.stripTrailingZeros().scale() <= 0;
  }

  private static boolean isBlank(@Nullable String value) {
    return value == null || value.isBlank();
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
