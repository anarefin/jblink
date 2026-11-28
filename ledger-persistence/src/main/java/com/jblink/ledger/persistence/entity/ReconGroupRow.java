package com.jblink.ledger.persistence.entity;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * A group of internal transactions (08 §5.3 {@code one_to_many}) summarised by the database: the
 * summed amount, the earliest {@code created_at}, the one currency or {@code MIXED}, and every
 * member's id, description and reference in member order.
 */
public record ReconGroupRow(
    String key,
    BigDecimal amount,
    Instant date,
    String currency,
    List<String> ids,
    List<String> descriptions,
    List<String> references) {

  public ReconGroupRow {
    ids = List.copyOf(ids);
    descriptions = List.copyOf(descriptions);
    references = List.copyOf(references);
  }
}
