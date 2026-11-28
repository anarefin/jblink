package com.jblink.ledger.common.filter;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.FilterValidationException;
import com.jblink.ledger.common.exception.ValidationException;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * Builds a {@link FilterQuery} from a GET query string (05 §13.1, Jblink {@code ParseFromQuery}) or
 * a {@code POST /{entity}/filter} body (05 §13.2, Jblink {@code ParseFiltersFromBody}). Only the
 * shape is checked here; field names are checked against the entity whitelist when the query is
 * compiled.
 */
public final class FilterRequests {

  public static final int MAX_FILTERS = 20;
  public static final int MAX_IN_VALUES = 100;
  public static final int MAX_VALUE_LENGTH = 1000;
  public static final int MAX_LIMIT = 100;
  public static final int DEFAULT_BODY_LIMIT = 20;

  static final String LOGICAL_OPERATOR = "logical_operator";
  static final String INVALID_LOGICAL = "invalid logical_operator: must be 'and' or 'or'";

  /** Query parameters that are never filters (05 §13.1). */
  static final Set<String> RESERVED =
      Set.of(
          "page",
          "per_page",
          "limit",
          "offset",
          "sort",
          "order",
          "order_by",
          LOGICAL_OPERATOR,
          "include",
          "with_queued",
          "from_source",
          "timestamp",
          "owner",
          "type");

  private static final Pattern INTEGER = Pattern.compile("-?[0-9]{1,18}");
  private static final Pattern DECIMAL = Pattern.compile("-?[0-9]+\\.[0-9]+");

  /** One body filter as sent, before its operator is resolved. */
  public record RawFilter(
      @Nullable String field,
      @Nullable String operator,
      @Nullable Object value,
      @Nullable List<@Nullable Object> values) {}

  private FilterRequests() {}

  /**
   * GET list parameters: {@code limit} (default {@code defaultLimit}, 1 to {@value #MAX_LIMIT}),
   * {@code offset}, {@code logical_operator} and {@code <field>_<op>=<value>} filters.
   *
   * @throws ValidationException {@code GEN_VALIDATION_ERROR} for a bad {@code limit} or {@code
   *     offset}
   * @throws FilterValidationException listing every malformed filter parameter
   */
  public static FilterQuery fromQuery(Map<String, List<String>> params, int defaultLimit) {
    int limit = intParam(params, "limit", defaultLimit, "Invalid limit value");
    if (limit < 1 || limit > MAX_LIMIT) {
      throw new ValidationException(ErrorCode.GEN_VALIDATION_ERROR, "Invalid limit value");
    }
    int offset = intParam(params, "offset", 0, "Invalid offset value");
    if (offset < 0) {
      throw new ValidationException(ErrorCode.GEN_VALIDATION_ERROR, "Invalid offset value");
    }

    List<FilterProblem> problems = new ArrayList<>();
    LogicalOperator logical = LogicalOperator.AND;
    String rawLogical = first(params, LOGICAL_OPERATOR);
    if (rawLogical != null) {
      Optional<LogicalOperator> resolved = LogicalOperator.resolve(rawLogical);
      if (resolved.isPresent()) {
        logical = resolved.get();
      } else {
        problems.add(new FilterProblem(LOGICAL_OPERATOR, INVALID_LOGICAL));
      }
    }

    List<FilterCondition> filters = new ArrayList<>();
    for (Map.Entry<String, List<String>> param : params.entrySet()) {
      String key = param.getKey();
      if (param.getValue().isEmpty() || RESERVED.contains(key.toLowerCase(Locale.ROOT))) {
        continue;
      }
      int split = key.lastIndexOf('_');
      if (split <= 0 || split == key.length() - 1) {
        problems.add(
            new FilterProblem(key, "invalid filter parameter: expected <field>_<operator>"));
        continue;
      }
      String operatorName = key.substring(split + 1);
      Optional<FilterOperator> operator = FilterOperator.resolve(operatorName);
      if (operator.isEmpty()) {
        problems.add(new FilterProblem(key, "invalid operator '" + operatorName + "'"));
        continue;
      }
      if (filters.size() >= MAX_FILTERS) {
        problems.add(
            new FilterProblem(key, "exceeded maximum number of filters (" + MAX_FILTERS + ")"));
        continue;
      }
      String value = param.getValue().getFirst();
      if (value.length() > MAX_VALUE_LENGTH) {
        problems.add(
            new FilterProblem(
                key, "value exceeds maximum length (" + MAX_VALUE_LENGTH + " chars)"));
        continue;
      }
      String field = key.substring(0, split);
      FilterCondition condition = queryCondition(key, field, operator.get(), value, problems);
      if (condition != null) {
        filters.add(condition);
      }
    }
    if (!problems.isEmpty()) {
      throw new FilterValidationException(FilterValidationException.INVALID_PARAMETERS, problems);
    }
    return new FilterQuery(filters, logical, limit, offset, null, SortOrder.DESC, false);
  }

  /**
   * A filter body: {@code limit} 1 to {@value #MAX_LIMIT} (absent or 0 means {@value
   * #DEFAULT_BODY_LIMIT}), a negative {@code offset} is 0, an unknown {@code sort_order} is {@code
   * desc}.
   *
   * @throws ValidationException {@code GEN_VALIDATION_ERROR} for a bad {@code limit}
   * @throws FilterValidationException for a bad logical operator or filter
   */
  public static FilterQuery fromBody(
      @Nullable List<RawFilter> rawFilters,
      @Nullable String logicalOperator,
      @Nullable Integer limit,
      @Nullable Integer offset,
      @Nullable String sortBy,
      @Nullable String sortOrder,
      boolean includeCount) {
    int resolvedLimit = limit == null || limit == 0 ? DEFAULT_BODY_LIMIT : limit;
    if (resolvedLimit < 1 || resolvedLimit > MAX_LIMIT) {
      throw new ValidationException(
          ErrorCode.GEN_VALIDATION_ERROR, "limit must be between 1 and " + MAX_LIMIT);
    }
    int resolvedOffset = offset == null || offset < 0 ? 0 : offset;
    LogicalOperator logical =
        LogicalOperator.resolve(logicalOperator == null ? "" : logicalOperator)
            .orElseThrow(() -> FilterValidationException.of(LOGICAL_OPERATOR, INVALID_LOGICAL));
    SortOrder order =
        "asc".equals(sortOrder == null ? null : sortOrder.trim().toLowerCase(Locale.ROOT))
            ? SortOrder.ASC
            : SortOrder.DESC;
    String sortField = sortBy == null ? "" : sortBy.trim().toLowerCase(Locale.ROOT);

    List<FilterProblem> problems = new ArrayList<>();
    List<FilterCondition> filters = new ArrayList<>();
    List<RawFilter> raw = rawFilters == null ? List.of() : rawFilters;
    if (raw.size() > MAX_FILTERS) {
      problems.add(
          new FilterProblem("filters", "exceeded maximum number of filters (" + MAX_FILTERS + ")"));
    }
    for (RawFilter f : raw) {
      String field = f.field() == null ? "" : f.field();
      if (field.isEmpty()) {
        problems.add(new FilterProblem("field", "field is required"));
        continue;
      }
      String operatorName = f.operator() == null ? "" : f.operator();
      Optional<FilterOperator> operator = FilterOperator.resolve(operatorName);
      if (operator.isEmpty()) {
        problems.add(
            new FilterProblem(
                field,
                "invalid operator '"
                    + operatorName
                    + "' for field '"
                    + field
                    + "': must be one of "
                    + FilterOperator.ALLOWED));
        continue;
      }
      List<@Nullable Object> values = f.values() == null ? List.of() : f.values();
      if (values.size() > MAX_IN_VALUES) {
        problems.add(
            new FilterProblem(field, "IN operator exceeds maximum values (" + MAX_IN_VALUES + ")"));
        continue;
      }
      filters.add(new FilterCondition(field, operator.get(), f.value(), values));
    }
    if (!problems.isEmpty()) {
      throw new FilterValidationException(problems.getFirst().message(), problems);
    }
    return new FilterQuery(
        filters,
        logical,
        resolvedLimit,
        resolvedOffset,
        sortField.isEmpty() ? null : sortField,
        order,
        includeCount);
  }

  private static @Nullable FilterCondition queryCondition(
      String key,
      String field,
      FilterOperator operator,
      String value,
      List<FilterProblem> problems) {
    return switch (operator) {
      case BETWEEN -> {
        String[] parts = value.split("\\|", -1);
        if (parts.length != 2) {
          problems.add(
              new FilterProblem(
                  key,
                  "between operator requires exactly 2 pipe-separated values (value1|value2)"));
          yield null;
        }
        yield new FilterCondition(
            field, operator, null, List.of(parseValue(parts[0]), parseValue(parts[1])));
      }
      case IN -> {
        String[] parts = value.split(",", -1);
        if (parts.length > MAX_IN_VALUES) {
          problems.add(
              new FilterProblem(key, "IN operator exceeds maximum values (" + MAX_IN_VALUES + ")"));
          yield null;
        }
        List<@Nullable Object> values = new ArrayList<>();
        for (String part : parts) {
          values.add(parseValue(part.trim()));
        }
        yield new FilterCondition(field, operator, null, values);
      }
      case ISNULL, ISNOTNULL -> FilterCondition.of(field, operator, null);
      default -> FilterCondition.of(field, operator, parseValue(value));
    };
  }

  /**
   * Jblink {@code parseValue}: an integer, a decimal or a boolean when the text is one, otherwise
   * the text. Dates stay text and are parsed by the compiler for timestamp fields.
   */
  static Object parseValue(String value) {
    if (INTEGER.matcher(value).matches()) {
      return Long.parseLong(value);
    }
    if (DECIMAL.matcher(value).matches()) {
      return new BigDecimal(value);
    }
    return switch (value) {
      case "true" -> true;
      case "false" -> false;
      default -> value;
    };
  }

  private static int intParam(
      Map<String, List<String>> params, String name, int defaultValue, String message) {
    String raw = first(params, name);
    if (raw == null) {
      return defaultValue;
    }
    try {
      return Integer.parseInt(raw.trim());
    } catch (NumberFormatException e) {
      throw new ValidationException(ErrorCode.GEN_VALIDATION_ERROR, message);
    }
  }

  private static @Nullable String first(Map<String, List<String>> params, String name) {
    List<String> values = params.get(name);
    return values == null || values.isEmpty() ? null : values.getFirst();
  }
}
