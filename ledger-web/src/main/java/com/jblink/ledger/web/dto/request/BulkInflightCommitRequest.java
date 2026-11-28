package com.jblink.ledger.web.dto.request;

import java.math.BigDecimal;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * {@code POST /transactions/inflight/bulk/commit} (05 §5; Jblink {@code
 * api/model.BulkInflightCommitRequest}). Amounts are read as decimals and checked by {@link
 * com.jblink.ledger.web.mapper.BulkInflightMapper} before anything reads their digits. {@code
 * dry_run} previews the items (03 §10).
 */
public record BulkInflightCommitRequest(
    @Nullable List<@Nullable Item> transactions,
    @Nullable Boolean skipQueue,
    @Nullable Boolean dryRun) {

  /**
   * One hold to commit: neither amount means the full remainder; {@code precise_amount} wins.
   * {@code dry_run} is a request option: an item's own is refused unless the request is a dry run,
   * so it is never silently ignored.
   */
  public record Item(
      @Nullable String transactionId,
      @Nullable BigDecimal amount,
      @Nullable BigDecimal preciseAmount,
      @Nullable Boolean dryRun) {}
}
