package com.jblink.ledger.service.model;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * {@code POST /balances} (05 §3, 01 §3.2), already validated and normalized at the boundary.
 *
 * @param ledgerId as the client sent it ({@code general_ledger_id} for the general ledger)
 * @param precision the fixed precision (D-15), or {@code null} to leave it to the first transaction
 * @param allocationStrategy {@code FIFO}, {@code LIFO} or {@code PROPORTIONAL}
 */
public record NewBalance(
    String ledgerId,
    String currency,
    @Nullable String identityId,
    @Nullable Long precision,
    @Nullable String indicator,
    boolean trackFundLineage,
    String allocationStrategy,
    Map<String, Object> metaData) {

  public NewBalance {
    if (precision != null && precision < 1) {
      throw new IllegalArgumentException("precision must be a positive integer");
    }
    metaData = Collections.unmodifiableMap(new LinkedHashMap<>(metaData));
  }
}
