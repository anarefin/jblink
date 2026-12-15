package com.jblink.ledger.web.mapper;

import com.jblink.ledger.common.filter.FilterQuery;
import com.jblink.ledger.common.filter.FilterRequests;
import com.jblink.ledger.service.model.FilteredPage;
import com.jblink.ledger.web.dto.request.FilterRequest;
import com.jblink.ledger.web.dto.response.FilterResponse;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.springframework.http.ResponseEntity;

/** The filter DSL at the HTTP boundary, shared by every filterable entity (05 §13). */
public final class FilterMapper {

  private FilterMapper() {}

  /** GET list parameters (05 §13.1). */
  public static FilterQuery fromQuery(Map<String, List<String>> params, int defaultLimit) {
    return FilterRequests.fromQuery(params, defaultLimit);
  }

  /** A {@code POST /{entity}/filter} body (05 §13.2); an absent body means no filters. */
  public static FilterQuery fromBody(FilterRequest body) {
    List<FilterRequests.RawFilter> filters =
        body.filters() == null
            ? List.of()
            : body.filters().stream()
                .map(f ->
                    new FilterRequests.RawFilter(f.field(), f.operator(), f.value(), f.values()))
                .toList();
    return FilterRequests.fromBody(
        filters,
        body.logicalOperator(),
        body.limit(),
        body.offset(),
        body.sortBy(),
        body.sortOrder(),
        Boolean.TRUE.equals(body.includeCount()));
  }

  /** A bare array, or {@code {data, total_count}} when the count was asked for. */
  public static <M, R> ResponseEntity<Object> toResponse(
      FilteredPage<M> page, Function<M, R> mapper) {
    List<R> data = page.data().stream().map(mapper).toList();
    Long total = page.totalCount();
    return ResponseEntity.ok(total == null ? data : new FilterResponse<>(data, total));
  }
}
