package com.jblink.ledger.queue.consumer;

import static org.assertj.core.api.Assertions.assertThat;

import com.jblink.ledger.common.exception.ConflictException;
import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.NotFoundException;
import com.jblink.ledger.common.exception.ResourceLockedException;
import com.jblink.ledger.common.exception.ValidationException;
import com.jblink.ledger.queue.consumer.FailureClassifier.Action;
import com.jblink.ledger.queue.consumer.FailureClassifier.Decision;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** 04 §3.4, a port of Jblink {@code cmd/workers.go:79-166} and {@code cmd/workers_test.go}. */
class FailureClassifierTest {

  static final RuntimeException INSUFFICIENT =
      new ValidationException(
          ErrorCode.TXN_INSUFFICIENT_FUNDS, "insufficient funds in source balance");
  static final RuntimeException OVERDRAFT =
      new ValidationException(
          ErrorCode.TXN_INSUFFICIENT_FUNDS, "transaction exceeds overdraft limit");
  static final RuntimeException LOCKED =
      new ResourceLockedException(ErrorCode.GEN_RESOURCE_LOCKED, "failed to acquire", null, null);
  static final RuntimeException CONFLICT =
      new ConflictException(ErrorCode.GEN_CONFLICT, "Optimistic locking failure");

  static FailureClassifier classifier(boolean rejectLockContention) {
    return new FailureClassifier(5, rejectLockContention);
  }

  // TestHasReachedMaxRetryAttempt.
  @ParameterizedTest(name = "{0}")
  @CsvSource({"below max, 4, false", "at max, 5, true", "above max, 6, true"})
  void hasReachedMaxRetryAttempt(String name, int retryCount, boolean want) {
    assertThat(FailureClassifier.hasReachedMaxRetryAttempt(5, retryCount)).isEqualTo(want);
  }

  @Test
  void aMaxOfZeroNeverStopsRetrying() {
    assertThat(FailureClassifier.hasReachedMaxRetryAttempt(0, 100)).isFalse();
  }

  // TestShouldRejectLockContentionImmediately.
  @Test
  void shouldRejectLockContentionImmediately() {
    assertThat(FailureClassifier.shouldRejectLockContentionImmediately(true, LOCKED)).isTrue();
    assertThat(
            FailureClassifier.shouldRejectLockContentionImmediately(
                true, new IllegalStateException("random transient database error")))
        .isFalse();
    assertThat(FailureClassifier.shouldRejectLockContentionImmediately(false, LOCKED)).isFalse();
  }

  @Test
  void insufficientFundsAreRejectedAtOnceUnlessTheTenantRetriesThem() {
    assertThat(classifier(false).decide(INSUFFICIENT, 0, false))
        .isEqualTo(new Decision(Action.REJECT, "insufficient_funds"));
    assertThat(classifier(false).decide(INSUFFICIENT, 0, true))
        .isEqualTo(new Decision(Action.RETRY, "insufficient_funds"));
    assertThat(classifier(false).decide(INSUFFICIENT, 5, true))
        .isEqualTo(new Decision(Action.REJECT, "insufficient_funds"));
  }

  @Test
  void businessFailuresAreRejectedWithoutRetrying() {
    assertThat(classifier(false).decide(OVERDRAFT, 0, true))
        .isEqualTo(new Decision(Action.REJECT, "overdraft_limit"));
    for (String message :
        new String[] {"currency mismatch: x", "precision mismatch: y", "zero amount"}) {
      assertThat(
              classifier(false)
                  .decide(
                      new ValidationException(ErrorCode.TXN_VALIDATION_ERROR, message), 0, true))
          .isEqualTo(new Decision(Action.REJECT, "validation"));
    }
  }

  @Test
  void lockContentionIsRetriedOrRejectedAtOnceByPolicy() {
    assertThat(classifier(false).decide(LOCKED, 0, false))
        .isEqualTo(new Decision(Action.RETRY, "lock_contention"));
    assertThat(classifier(true).decide(LOCKED, 0, false))
        .isEqualTo(new Decision(Action.REJECT, "lock_contention"));
    assertThat(classifier(false).decide(LOCKED, 5, false))
        .isEqualTo(new Decision(Action.REJECT, "max_retries"));
  }

  @Test
  void anOptimisticLockConflictIsRetriedEvenWhenLockContentionRejectsAtOnce() {
    assertThat(classifier(true).decide(CONFLICT, 0, false))
        .isEqualTo(new Decision(Action.RETRY, "optimistic_lock"));
  }

  @Test
  void anyOtherErrorIsRetriedThenRejectedAtMaxAttempts() {
    RuntimeException other = new IllegalStateException("connection reset");
    assertThat(classifier(false).decide(other, 4, false))
        .isEqualTo(new Decision(Action.RETRY, "other"));
    assertThat(classifier(false).decide(other, 5, false))
        .isEqualTo(new Decision(Action.REJECT, "max_retries"));
    assertThat(
            classifier(false)
                .decide(
                    new NotFoundException(ErrorCode.BAL_NOT_FOUND, "Balance not found"), 0, false))
        .isEqualTo(new Decision(Action.RETRY, "other"));
  }

  @Test
  void theReasonStoredOnARejectionIsTheLedgerMessageOrAGenericOne() {
    assertThat(FailureClassifier.rejectionMessage(INSUFFICIENT, 0))
        .isEqualTo("insufficient funds in source balance");
    assertThat(FailureClassifier.rejectionMessage(new IllegalStateException("jdbc url=..."), 5))
        .isEqualTo("transaction could not be processed after 6 attempts");
  }
}
