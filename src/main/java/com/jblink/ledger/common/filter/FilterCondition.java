package com.jblink.ledger.common.filter;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * One filter. {@code field} is a whitelisted field name or a {@code meta_data.<key>} path; operands
 * are scalars ({@link String}, {@link Long}, {@link java.math.BigInteger}, {@link
 * java.math.BigDecimal} or {@link Boolean}). Nothing here is trusted: the field is checked against
 * the entity whitelist, and every operand bound as a parameter, when the filter is compiled.
 *
 * @param value the operand of single-value operators
 * @param values the operands of {@code in} and {@code between}
 */
public record FilterCondition(
    String field, FilterOperator operator, @Nullable Object value, List<@Nullable Object> values) {

  // Explicit, not compact: javac records the element @Nullable of a compact constructor's
  // parameters as a FIELD annotation, so incremental builds reading this class file would see
  // List<Object> and NullAway would reject List<@Nullable Object> arguments.
  public FilterCondition(
      String field,
      FilterOperator operator,
      @Nullable Object value,
      List<@Nullable Object> values) {
    this.field = field;
    this.operator = operator;
    this.value = value;
    this.values = Collections.unmodifiableList(new ArrayList<>(values));
  }

  public static FilterCondition of(String field, FilterOperator operator, @Nullable Object value) {
    return new FilterCondition(field, operator, value, List.of());
  }

  /** The same filter on other operands. */
  public FilterCondition withOperands(@Nullable Object newValue, List<@Nullable Object> newValues) {
    return new FilterCondition(field, operator, newValue, newValues);
  }
}
