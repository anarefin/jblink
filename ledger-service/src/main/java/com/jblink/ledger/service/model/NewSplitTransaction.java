package com.jblink.ledger.service.model;

import java.util.List;

/**
 * A split {@code POST /transactions} (03 §5, 05 §6.1): exactly one of {@code sources} and {@code
 * destinations} is non-empty, and {@code transaction}'s field on that side is {@code ""}.
 */
public record NewSplitTransaction(
    NewTransaction transaction, List<Distribution> sources, List<Distribution> destinations) {

  public NewSplitTransaction {
    sources = List.copyOf(sources);
    destinations = List.copyOf(destinations);
    if (sources.isEmpty() == destinations.isEmpty()) {
      throw new IllegalArgumentException("exactly one side of a split has distributions");
    }
  }
}
