package com.jblink.ledger.web.dto.request;

import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * The {@code POST /{entity}/filter} body shared by every filterable entity (05 §13.2, Jblink {@code
 * FilterRequest}). Checked by {@link com.jblink.ledger.common.filter.FilterRequests#fromBody}, not
 * by bean validation, so its errors match Jblink's.
 */
public record FilterRequest(
    @Nullable List<Filter> filters,
    @Nullable String logicalOperator,
    @Nullable Integer limit,
    @Nullable Integer offset,
    @Nullable String sortBy,
    @Nullable String sortOrder,
    @Nullable Boolean includeCount) {

  /** One filter: {@code value} for single-operand operators, {@code values} for in/between. */
  public record Filter(
      @Nullable String field,
      @Nullable String operator,
      @Nullable Object value,
      @Nullable List<@Nullable Object> values) {}
}
