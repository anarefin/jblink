package com.jblink.ledger.persistence.specification;

import com.jblink.ledger.common.exception.FilterValidationException;
import com.jblink.ledger.common.filter.FilterCondition;
import com.jblink.ledger.common.filter.FilterOperator;
import com.jblink.ledger.common.filter.FilterProblem;
import com.jblink.ledger.common.filter.FilterQuery;
import com.jblink.ledger.common.filter.LogicalOperator;
import com.jblink.ledger.common.filter.SortOrder;
import com.jblink.ledger.common.util.Money;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.json.JsonMapper;

/**
 * Compiles a {@link FilterQuery} against a {@link FilterSchema} into SQL fragments and named
 * parameters (05 §13.2), a port of Jblink {@code internal/filter/sql_builder.go} and {@code
 * sql_json.go} onto native SQL (ruling 1).
 *
 * <p>Safety rules: every SQL identifier comes from the schema, never from the request; every value,
 * including a {@code meta_data} key, is a bound parameter; a field or key the whitelist does not
 * allow is refused, never dropped (dropping would run the query unfiltered). All problems of one
 * request are reported together as a {@link FilterValidationException}.
 */
public final class FilterCompiler {

  static final String META_PREFIX = "meta_data.";
  static final Pattern JSON_KEY = Pattern.compile("^[a-zA-Z][a-zA-Z0-9_]*$");
  static final Pattern NUMBER = Pattern.compile("-?[0-9]+(\\.[0-9]+)?");

  /**
   * Matches the text of a JSON value that PostgreSQL can cast to {@code numeric}. Written without
   * {@code ?} and braces, which native-query parsers treat as parameter and escape syntax.
   */
  static final String NUMERIC_TEXT = "'^(-|)[0-9]+([.][0-9]+|)$'";

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private static final Pattern DATE = Pattern.compile("(\\d{4})[-/](\\d{2})[-/](\\d{2})");

  private final FilterSchema schema;
  private final Map<String, Object> parameters = new LinkedHashMap<>();
  private final List<FilterProblem> problems = new ArrayList<>();

  private FilterCompiler(FilterSchema schema) {
    this.schema = schema;
  }

  /**
   * Compiles {@code query} against the whitelist of {@code schema}.
   *
   * @throws FilterValidationException listing every refused filter or sort field
   */
  public static CompiledFilter compile(FilterSchema schema, FilterQuery query) {
    return new FilterCompiler(schema).run(query);
  }

  private CompiledFilter run(FilterQuery query) {
    List<String> conditions = new ArrayList<>();
    for (FilterCondition filter : query.filters()) {
      String condition = condition(filter);
      if (condition != null) {
        conditions.add("(" + condition + ")");
      }
    }
    String orderBy = orderBy(query.sortBy(), query.sortOrder());
    if (!problems.isEmpty()) {
      throw new FilterValidationException(problems.getFirst().message(), problems);
    }
    String joiner = query.logicalOperator() == LogicalOperator.OR ? " OR " : " AND ";
    return new CompiledFilter(String.join(joiner, conditions), orderBy, parameters);
  }

  private String orderBy(@Nullable String sortBy, SortOrder order) {
    String column = schema.defaultSort();
    if (sortBy != null) {
      Optional<FilterSchema.Field> field = schema.field(sortBy);
      if (field.isPresent()
          && field.get() instanceof FilterSchema.Column c
          && c.type() != ColumnType.JSONB) {
        column = c.column();
      } else {
        problems.add(new FilterProblem("sort_by", "invalid sort_by field"));
      }
    }
    String direction = order == SortOrder.ASC ? "ASC" : "DESC";
    return column + " " + direction + ", " + schema.tieBreaker() + " " + direction;
  }

  private @Nullable String condition(FilterCondition f) {
    if (!checkArity(f) || !checkBounded(f)) {
      return null;
    }
    if (f.field().startsWith(META_PREFIX)) {
      Optional<FilterSchema.Field> meta = schema.field("meta_data");
      if (meta.isPresent() && meta.get() instanceof FilterSchema.Column c) {
        String key = f.field().substring(META_PREFIX.length());
        if (!JSON_KEY.matcher(key).matches()) {
          return problem(
              f,
              "invalid JSON key '"
                  + key
                  + "' in field '"
                  + f.field()
                  + "': must match pattern ^[a-zA-Z][a-zA-Z0-9_]*$");
        }
        return metaCondition(c.column(), key, f);
      }
    }
    Optional<FilterSchema.Field> field = schema.field(f.field());
    if (field.isEmpty()) {
      return problem(f, "invalid field '" + f.field() + "' for table '" + schema.entity() + "'");
    }
    return switch (field.get()) {
      case FilterSchema.Column c -> columnCondition(c, f);
      case FilterSchema.AnyOf a -> anyOfCondition(a, f);
      case FilterSchema.Lookup l -> lookupCondition(l, f);
    };
  }

  /** {@code (col IN (SELECT b.key FROM table b WHERE b.column <op> …) OR …)}, bound once. */
  private @Nullable String lookupCondition(FilterSchema.Lookup l, FilterCondition f) {
    String inner =
        columnCondition(new FilterSchema.Column(l.name(), "b." + l.column(), l.type()), f);
    if (inner == null) {
      return null;
    }
    String subquery = "SELECT b." + l.key() + " FROM " + l.table() + " b WHERE " + inner;
    List<String> parts =
        l.columns().stream().map(column -> column + " IN (" + subquery + ")").toList();
    return "(" + String.join(" OR ", parts) + ")";
  }

  /** Jblink {@code Validate}: malformed operands are an error, never a silently dropped filter. */
  private boolean checkArity(FilterCondition f) {
    String op = f.operator().wireName();
    return switch (f.operator()) {
      case IN -> {
        if (f.values().isEmpty()) {
          problem(
              f,
              "operator 'in' for field '"
                  + f.field()
                  + "' requires at least one value in 'values'");
          yield false;
        }
        yield true;
      }
      case BETWEEN -> {
        if (f.values().size() != 2) {
          problem(
              f,
              "operator 'between' for field '"
                  + f.field()
                  + "' requires exactly two values in 'values', got "
                  + f.values().size());
          yield false;
        }
        yield true;
      }
      case ISNULL, ISNOTNULL -> true;
      default -> {
        if (f.value() == null) {
          problem(f, "operator '" + op + "' for field '" + f.field() + "' requires a value");
          yield false;
        }
        yield true;
      }
    };
  }

  /**
   * Every numeric operand must pass {@link Money#isBounded} before it is converted, bound or
   * printed: {@code 1E+999999999} would otherwise become a billion-digit string or overflow the
   * database's numeric.
   */
  private boolean checkBounded(FilterCondition f) {
    List<@Nullable Object> operands = new ArrayList<>(f.values());
    operands.add(f.value());
    for (Object operand : operands) {
      BigDecimal number =
          switch (operand) {
            case BigDecimal d -> d;
            case BigInteger i -> new BigDecimal(i);
            case String s when NUMBER.matcher(s.trim()).matches() -> new BigDecimal(s.trim());
            case null, default -> null;
          };
      if (number != null && !Money.isBounded(number)) {
        problem(f, "invalid value for field '" + f.field() + "': number out of range");
        return false;
      }
    }
    return true;
  }

  private @Nullable String columnCondition(FilterSchema.Column c, FilterCondition f) {
    String col = c.column();
    FilterOperator op = f.operator();
    if (op.isNullCheck()) {
      return col + (op == FilterOperator.ISNULL ? " IS NULL" : " IS NOT NULL");
    }
    if (c.type() == ColumnType.JSONB) {
      return problem(
          f,
          "field '"
              + f.field()
              + "' supports only isnull and isnotnull; filter on "
              + f.field()
              + ".<key>");
    }
    if ((op == FilterOperator.LIKE || op == FilterOperator.ILIKE) && c.type() != ColumnType.TEXT) {
      return problem(
          f,
          "operator '"
              + op.wireName()
              + "' is only supported on text fields, not '"
              + f.field()
              + "'");
    }
    if (op == FilterOperator.EQ && c.type() == ColumnType.TIMESTAMP) {
      Timestamp ts = timestamp(f, f.value());
      if (ts == null) {
        return null;
      }
      return col + " >= " + bind(ts.floor()) + " AND " + col + " < " + bind(ts.ceiling());
    }
    return switch (op) {
      case IN -> {
        List<Object> values = new ArrayList<>();
        for (Object v : f.values()) {
          Object typed = typed(c.type(), f, v);
          if (typed == null) {
            yield null;
          }
          values.add(typed);
        }
        yield col + " IN (" + bind(values) + ")";
      }
      case BETWEEN -> {
        Object low = typed(c.type(), f, f.values().get(0));
        Object high = typed(c.type(), f, f.values().get(1));
        yield low == null || high == null
            ? null
            : col + " BETWEEN " + bind(low) + " AND " + bind(high);
      }
      default -> {
        Object value = typed(c.type(), f, f.value());
        yield value == null ? null : col + " " + comparison(op) + " " + bind(value);
      }
    };
  }

  private @Nullable String anyOfCondition(FilterSchema.AnyOf a, FilterCondition f) {
    FilterOperator op = f.operator();
    if (!FilterSchema.AnyOf.OPERATORS.contains(op)) {
      return problem(
          f,
          "operator '"
              + op.wireName()
              + "' is not supported for field '"
              + a.name()
              + "' on "
              + schema.entity()
              + ": must be one of eq, ne, in, isnull, isnotnull");
    }
    String param;
    String each;
    String joiner;
    switch (op) {
      case ISNULL -> {
        param = "";
        each = " IS NULL";
        joiner = " AND ";
      }
      case ISNOTNULL -> {
        param = "";
        each = " IS NOT NULL";
        joiner = " OR ";
      }
      case IN -> {
        List<Object> values = new ArrayList<>();
        for (Object v : f.values()) {
          Object typed = typed(a.type(), f, v);
          if (typed == null) {
            return null;
          }
          values.add(typed);
        }
        param = bind(values);
        each = " IN (" + param + ")";
        joiner = " OR ";
      }
      case NE -> {
        Object value = typed(a.type(), f, f.value());
        if (value == null) {
          return null;
        }
        param = bind(value);
        each = " <> " + param;
        joiner = " AND ";
      }
      default -> {
        Object value = typed(a.type(), f, f.value());
        if (value == null) {
          return null;
        }
        param = bind(value);
        each = " = " + param;
        joiner = " OR ";
      }
    }
    List<String> parts = a.columns().stream().map(column -> column + each).toList();
    return "(" + String.join(joiner, parts) + ")";
  }

  /**
   * {@code meta_data.<key>}: equality is a JSONB containment of a bound one-key document (so it can
   * use a GIN index and matches numbers and booleans by type); other operators read the key's text
   * through {@code jsonb_extract_path_text} with the key bound, and numeric comparisons cast only
   * values that look numeric, so other documents never fail the query.
   */
  private @Nullable String metaCondition(String column, String key, FilterCondition f) {
    FilterOperator op = f.operator();
    if (op == FilterOperator.EQ) {
      Object value = jsonScalar(f, f.value());
      if (value == null) {
        return null;
      }
      return column
          + " @> CAST("
          + bind(JSON.writeValueAsString(Map.of(key, value)))
          + " AS jsonb)";
    }
    String text = "jsonb_extract_path_text(" + column + ", " + bind(key) + ")";
    return switch (op) {
      case ISNULL -> text + " IS NULL";
      case ISNOTNULL -> text + " IS NOT NULL";
      case IN -> {
        List<Object> values = new ArrayList<>();
        for (Object v : f.values()) {
          Object s = typed(ColumnType.TEXT, f, v);
          if (s == null) {
            yield null;
          }
          values.add(s);
        }
        yield text + " IN (" + bind(values) + ")";
      }
      case BETWEEN -> {
        Object low = f.values().get(0);
        Object high = f.values().get(1);
        if (isNumeric(low) && isNumeric(high)) {
          yield numericText(text)
              + " BETWEEN "
              + bind(numeric(low))
              + " AND "
              + bind(numeric(high));
        }
        Object lowText = typed(ColumnType.TEXT, f, low);
        Object highText = typed(ColumnType.TEXT, f, high);
        yield lowText == null || highText == null
            ? null
            : text + " BETWEEN " + bind(lowText) + " AND " + bind(highText);
      }
      case GT, GTE, LT, LTE -> {
        if (isNumeric(f.value())) {
          yield numericText(text) + " " + comparison(op) + " " + bind(numeric(f.value()));
        }
        Object value = typed(ColumnType.TEXT, f, f.value());
        yield value == null ? null : text + " " + comparison(op) + " " + bind(value);
      }
      default -> {
        Object value = typed(ColumnType.TEXT, f, f.value());
        yield value == null ? null : text + " " + comparison(op) + " " + bind(value);
      }
    };
  }

  private static String numericText(String text) {
    return "(CASE WHEN " + text + " ~ " + NUMERIC_TEXT + " THEN CAST(" + text + " AS numeric) END)";
  }

  private static String comparison(FilterOperator op) {
    return switch (op) {
      case EQ -> "=";
      case NE -> "<>";
      case GT -> ">";
      case GTE -> ">=";
      case LT -> "<";
      case LTE -> "<=";
      case LIKE -> "LIKE";
      case ILIKE -> "ILIKE";
      default -> throw new IllegalArgumentException("not a comparison: " + op);
    };
  }

  /** Converts an operand to what the column binds, or records a problem and returns null. */
  private @Nullable Object typed(ColumnType type, FilterCondition f, @Nullable Object value) {
    if (value == null) {
      problem(
          f,
          "operator '"
              + f.operator().wireName()
              + "' for field '"
              + f.field()
              + "' requires a value");
      return null;
    }
    if (!isScalar(value)) {
      problem(f, "invalid value for field '" + f.field() + "': expected a scalar");
      return null;
    }
    return switch (type) {
      case TEXT, JSONB -> text(value);
      case NUMERIC -> {
        if (!isNumeric(value)) {
          problem(f, "invalid value for field '" + f.field() + "': expected a number");
          yield null;
        }
        yield numeric(value);
      }
      case TIMESTAMP -> {
        Timestamp ts = timestamp(f, value);
        yield ts == null ? null : ts.floor();
      }
    };
  }

  private @Nullable Object jsonScalar(FilterCondition f, @Nullable Object value) {
    if (value == null || !isScalar(value)) {
      problem(f, "invalid value for field '" + f.field() + "': expected a scalar");
      return null;
    }
    return value;
  }

  private static boolean isScalar(Object value) {
    return value instanceof String || value instanceof Number || value instanceof Boolean;
  }

  private static boolean isNumeric(@Nullable Object value) {
    return value instanceof Long
        || value instanceof Integer
        || value instanceof Short
        || value instanceof BigInteger
        || value instanceof BigDecimal
        || (value instanceof String s && NUMBER.matcher(s.trim()).matches());
  }

  private static BigDecimal numeric(@Nullable Object value) {
    return switch (value) {
      case BigDecimal d -> d;
      case BigInteger i -> new BigDecimal(i);
      case String s -> new BigDecimal(s.trim());
      case Number n -> new BigDecimal(n.toString());
      case null, default -> throw new IllegalArgumentException("not numeric");
    };
  }

  private static String text(Object value) {
    return value instanceof BigDecimal d ? d.toPlainString() : value.toString();
  }

  private String bind(Object value) {
    String name = "p" + (parameters.size() + 1);
    parameters.put(name, value);
    return ":" + name;
  }

  private @Nullable String problem(FilterCondition f, String message) {
    problems.add(new FilterProblem(f.field(), message));
    return null;
  }

  /**
   * A parsed date or timestamp and the unit its text was precise to (Jblink {@code datetime.go}).
   */
  record Timestamp(Instant floor, Instant ceiling) {}

  private @Nullable Timestamp timestamp(FilterCondition f, @Nullable Object value) {
    Timestamp ts = value instanceof String s ? parseTimestamp(s.trim()) : null;
    if (ts == null) {
      problem(f, "invalid value for field '" + f.field() + "': expected a date or timestamp");
    }
    return ts;
  }

  /** Jblink's accepted formats; text without an offset is UTC. */
  static @Nullable Timestamp parseTimestamp(String text) {
    Matcher date = DATE.matcher(text);
    try {
      if (date.matches()) {
        Instant floor =
            LocalDate.of(
                    Integer.parseInt(date.group(1)),
                    Integer.parseInt(date.group(2)),
                    Integer.parseInt(date.group(3)))
                .atStartOfDay(ZoneOffset.UTC)
                .toInstant();
        return new Timestamp(floor, floor.plus(1, ChronoUnit.DAYS));
      }
      String iso = text.replace(' ', 'T');
      Instant instant;
      try {
        instant = OffsetDateTime.parse(iso).toInstant();
      } catch (DateTimeParseException e) {
        instant = LocalDateTime.parse(iso).toInstant(ZoneOffset.UTC);
      }
      ChronoUnit unit = precision(text);
      Instant floor = instant.truncatedTo(unit);
      return new Timestamp(floor, floor.plus(1, unit));
    } catch (java.time.DateTimeException | NumberFormatException e) {
      return null;
    }
  }

  /** Jblink {@code getDatePrecisionFromString}. */
  private static ChronoUnit precision(String text) {
    int dot = text.indexOf('.');
    if (dot >= 0) {
      String fraction = text.substring(dot + 1).replaceAll("[Z+\\-].*$", "");
      return fraction.length() >= 6 ? ChronoUnit.MICROS : ChronoUnit.MILLIS;
    }
    long colons = text.chars().filter(c -> c == ':').count();
    // An offset such as +01:00 adds a colon of its own.
    if (text.matches(".*[+\\-]\\d{2}:\\d{2}$") && text.indexOf('T') > 0) {
      colons -= 1;
    }
    if (colons >= 2) {
      return ChronoUnit.SECONDS;
    }
    if (colons == 1) {
      return ChronoUnit.MINUTES;
    }
    return ChronoUnit.HOURS;
  }
}
