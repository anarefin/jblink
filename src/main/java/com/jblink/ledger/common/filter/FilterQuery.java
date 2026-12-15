package com.jblink.ledger.common.filter;

import java.util.List;
import java.util.function.UnaryOperator;
import org.jspecify.annotations.Nullable;

/**
 * A parsed list or filter request (05 §13): the filters, how they combine, the page and the order.
 *
 * @param sortBy a field to sort by, or {@code null} for the entity's default
 * @param includeCount whether the caller asked for {@code total_count}
 */
public record FilterQuery(
    List<FilterCondition> filters,
    LogicalOperator logicalOperator,
    int limit,
    int offset,
    @Nullable String sortBy,
    SortOrder sortOrder,
    boolean includeCount) {

  public FilterQuery {
    filters = List.copyOf(filters);
  }

  /** No filters, newest first. */
  public static FilterQuery page(int limit, int offset) {
    return new FilterQuery(
        List.of(), LogicalOperator.AND, limit, offset, null, SortOrder.DESC, false);
  }

  /** The same query with each filter replaced by {@code mapper}'s result. */
  public FilterQuery mapFilters(UnaryOperator<FilterCondition> mapper) {
    return new FilterQuery(
        filters.stream().map(mapper).toList(),
        logicalOperator,
        limit,
        offset,
        sortBy,
        sortOrder,
        includeCount);
  }
}
