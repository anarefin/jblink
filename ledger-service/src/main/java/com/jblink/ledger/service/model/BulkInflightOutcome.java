package com.jblink.ledger.service.model;

import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * The answer to a bulk commit or void (05 §5; Jblink {@code BulkInflightResponse}): {@code
 * succeeded + failed == results.size()}; a queued item counts as succeeded, as in Jblink.
 */
public record BulkInflightOutcome(int succeeded, int failed, List<Result> results) {

  public static final String SUCCEEDED = "succeeded";
  public static final String FAILED = "failed";
  public static final String QUEUED = "queued";

  /**
   * One item's result.
   *
   * @param status {@code succeeded}, {@code failed} or {@code queued}
   * @param code {@code null} when succeeded, else an IF-12 code ({@link BulkInflightCode})
   * @param message why it failed or was already queued, else {@code null}
   */
  public record Result(
      String transactionId,
      String status,
      @Nullable BulkInflightCode code,
      @Nullable String message) {

    public boolean failed() {
      return FAILED.equals(status);
    }
  }

  public static BulkInflightOutcome of(List<Result> results) {
    int failed = (int) results.stream().filter(Result::failed).count();
    return new BulkInflightOutcome(results.size() - failed, failed, List.copyOf(results));
  }
}
