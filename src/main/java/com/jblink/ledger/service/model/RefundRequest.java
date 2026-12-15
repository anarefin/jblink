package com.jblink.ledger.service.model;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * {@code POST /refund-transaction/{id}} (05 §5; 03 §8; Jblink {@code RefundOptions}). The body
 * carries no amount: a refund moves the stored {@code precise_amount} back.
 *
 * @param description replaces the original's unless blank
 * @param metaData merged over the original's; these keys win (server-owned flags excepted, D-9)
 * @param dryRun preview only ({@link com.jblink.ledger.service.DryRunService#refund})
 */
public record RefundRequest(
    String transactionId,
    boolean skipQueue,
    @Nullable String description,
    Map<String, Object> metaData,
    boolean dryRun) {

  public RefundRequest {
    metaData = Collections.unmodifiableMap(new LinkedHashMap<>(metaData));
  }

  /** A refund with no options: queued, inheriting the original's description and metadata. */
  public static RefundRequest of(String transactionId) {
    return new RefundRequest(transactionId, false, null, Map.of(), false);
  }
}
