package com.jblink.ledger.web.dto.request;

import java.math.BigDecimal;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * {@code POST /transactions/inflight/bulk/commit} (05 §5; Blnk {@code
 * api/model.BulkInflightCommitRequest}). Amounts are read as decimals and checked by {@link
 * com.jblink.ledger.web.mapper.BulkInflightMapper} before anything reads their digits. {@code
 * dry_run} is ticket 25.
 */
public record BulkInflightCommitRequest(
    @Nullable List<@Nullable Item> transactions,
    @Nullable Boolean skipQueue,
    @Nullable Boolean dryRun) {

  /** One hold to commit: neither amount means the full remainder; {@code precise_amount} wins. */
  public record Item(
      @Nullable String transactionId,
      @Nullable BigDecimal amount,
      @Nullable BigDecimal preciseAmount) {}
}
