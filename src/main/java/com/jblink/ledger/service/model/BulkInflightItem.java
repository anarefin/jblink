package com.jblink.ledger.service.model;

import java.math.BigDecimal;
import java.math.BigInteger;
import org.jspecify.annotations.Nullable;

/**
 * One item of a bulk commit or void (05 §5), with the amounts of {@link InflightActionRequest}:
 * already bounded and checked by the web layer; ignored for a void. Neither means the remainder.
 */
public record BulkInflightItem(
    String transactionId, @Nullable BigDecimal amount, @Nullable BigInteger preciseAmount) {

  public static BulkInflightItem of(String transactionId) {
    return new BulkInflightItem(transactionId, null, null);
  }
}
