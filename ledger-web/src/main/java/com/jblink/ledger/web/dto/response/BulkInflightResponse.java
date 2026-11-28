package com.jblink.ledger.web.dto.response;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * 200 of {@code POST /transactions/inflight/bulk/{commit|void}} (05 §5; Jblink {@code
 * BulkInflightResponse}): {@code succeeded + failed == results.size()}.
 */
public record BulkInflightResponse(int succeeded, int failed, List<Result> results) {

  /** One item; {@code code} and {@code message} are omitted when empty, as in Jblink. */
  public record Result(
      String transactionId,
      String status,
      @JsonInclude(JsonInclude.Include.NON_NULL) @Nullable String code,
      @JsonInclude(JsonInclude.Include.NON_NULL) @Nullable String message) {}
}
