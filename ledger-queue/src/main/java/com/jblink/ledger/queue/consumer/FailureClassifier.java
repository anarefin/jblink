package com.jblink.ledger.queue.consumer;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.LedgerException;
import com.jblink.ledger.service.domain.FundsCheck;

/**
 * The retry-or-reject table of 04 §3.4, a port of Jblink {@code cmd/workers.go:79-166}. Pure: it
 * decides from the error code (D-3), never from message substrings, and from how many tries already
 * failed ({@code retryCount}, 0 on the first try, as asynq counts).
 *
 * <table>
 *   <caption>decisions</caption>
 *   <tr><th>failure</th><th>decision</th></tr>
 *   <tr><td>insufficient funds</td><td>reject; with insufficient-fund retries, retry until max</td>
 *   <tr><td>overdraft limit, currency or precision mismatch, validation, zero amount</td>
 *       <td>reject</td>
 *   <tr><td>lock contention</td><td>retry until max, or reject at once by policy</td>
 *   <tr><td>optimistic-lock conflict</td><td>retry until max (never rejected at once)</td>
 *   <tr><td>anything else</td><td>retry until max, then reject</td>
 * </table>
 *
 * Duplicate references never get here: the processor reports them as already processed.
 */
public final class FailureClassifier {

  public static final String INSUFFICIENT_FUNDS = "insufficient_funds";
  public static final String OVERDRAFT_LIMIT = "overdraft_limit";
  public static final String VALIDATION = "validation";
  public static final String LOCK_CONTENTION = "lock_contention";
  public static final String OPTIMISTIC_LOCK = "optimistic_lock";
  public static final String MAX_RETRIES = "max_retries";
  public static final String OTHER = "other";

  /** What to do with a failed try. */
  public enum Action {
    RETRY,
    REJECT
  }

  /**
   * A decision.
   *
   * @param reason the bounded metric tag ({@code ledger.worker.retries.total} or {@code
   *     ledger.transaction.rejected.total})
   */
  public record Decision(Action action, String reason) {}

  private final int maxRetryAttempts;
  private final boolean rejectLockContentionImmediately;

  /**
   * A classifier for the given policy.
   *
   * @param maxRetryAttempts {@code ledger.queue.max-retry-attempts}; 0 or less retries forever
   */
  public FailureClassifier(int maxRetryAttempts, boolean rejectLockContentionImmediately) {
    this.maxRetryAttempts = maxRetryAttempts;
    this.rejectLockContentionImmediately = rejectLockContentionImmediately;
  }

  /**
   * Decides what to do with {@code failure}.
   *
   * @param retryCount tries of this task that failed before this one
   * @param insufficientFundRetries the tenant's {@code insufficient-fund-retries}
   */
  public Decision decide(
      RuntimeException failure, int retryCount, boolean insufficientFundRetries) {
    boolean atMax = hasReachedMaxRetryAttempt(maxRetryAttempts, retryCount);
    if (failure instanceof LedgerException le) {
      ErrorCode code = le.code();
      if (code == ErrorCode.TXN_INSUFFICIENT_FUNDS) {
        if (FundsCheck.OVERDRAFT_LIMIT_EXCEEDED.equals(le.getMessage())) {
          return new Decision(Action.REJECT, OVERDRAFT_LIMIT);
        }
        return new Decision(
            insufficientFundRetries && !atMax ? Action.RETRY : Action.REJECT, INSUFFICIENT_FUNDS);
      }
      if (code.status() == 400) {
        // currency (D-1) and precision (D-15) mismatches, zero amount, any validation error
        return new Decision(Action.REJECT, VALIDATION);
      }
      if (shouldRejectLockContentionImmediately(rejectLockContentionImmediately, failure)) {
        return new Decision(Action.REJECT, LOCK_CONTENTION);
      }
      if (code == ErrorCode.GEN_RESOURCE_LOCKED) {
        return atMax ? new Decision(Action.REJECT, MAX_RETRIES) : retry(LOCK_CONTENTION);
      }
      if (code == ErrorCode.GEN_CONFLICT) {
        return atMax ? new Decision(Action.REJECT, MAX_RETRIES) : retry(OPTIMISTIC_LOCK);
      }
    }
    return atMax ? new Decision(Action.REJECT, MAX_RETRIES) : retry(OTHER);
  }

  /** A port of Jblink's function of the same name: a max of 0 or less never stops retrying. */
  public static boolean hasReachedMaxRetryAttempt(int maxRetryAttempts, int retryCount) {
    return maxRetryAttempts > 0 && retryCount >= maxRetryAttempts;
  }

  /** A port of Jblink's function of the same name. */
  public static boolean shouldRejectLockContentionImmediately(
      boolean rejectLockContentionImmediately, RuntimeException failure) {
    return rejectLockContentionImmediately && isLockContention(failure);
  }

  /** The balance multi-lock was not acquired within the wait timeout (04 §2). */
  public static boolean isLockContention(RuntimeException failure) {
    return failure instanceof LedgerException le && le.code() == ErrorCode.GEN_RESOURCE_LOCKED;
  }

  /**
   * The {@code jblink_rejection_reason} stored for {@code failure}: the ledger's own message
   * (Jblink stores {@code err.Error()}), or a generic one for an unexpected error, whose message
   * may carry internals.
   */
  public static String rejectionMessage(RuntimeException failure, int retryCount) {
    if (failure instanceof LedgerException le && le.getMessage() != null) {
      return le.getMessage();
    }
    return "transaction could not be processed after %d attempts".formatted(retryCount + 1);
  }

  private static Decision retry(String reason) {
    return new Decision(Action.RETRY, reason);
  }
}
