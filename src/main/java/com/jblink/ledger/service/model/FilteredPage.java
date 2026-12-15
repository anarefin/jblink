package com.jblink.ledger.service.model;

import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * One page of a filtered list (05 §13.2).
 *
 * @param totalCount how many rows match all filters, when the caller asked for it
 */
public record FilteredPage<T>(List<T> data, @Nullable Long totalCount) {

  public FilteredPage {
    data = List.copyOf(data);
  }
}
