package com.jblink.ledger.web.dto.response;

import java.util.List;

/** A filter result with {@code include_count=true} (05 §13.2): {@code {data, total_count}}. */
public record FilterResponse<T>(List<T> data, long totalCount) {

  public FilterResponse {
    data = List.copyOf(data);
  }
}
