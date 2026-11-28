package com.jblink.ledger.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.ResourceLockedException;
import com.jblink.ledger.common.exception.ValidationException;
import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.common.util.IdGenerator;
import com.jblink.ledger.service.QueuedTransactionProcessor;
import com.jblink.ledger.service.QueuedTransactionRejecter;
import com.jblink.ledger.service.TenantService;
import com.jblink.ledger.service.config.RecoveryProperties;
import com.jblink.ledger.service.domain.FundsCheck;
import com.jblink.ledger.service.model.RecoveryRun;
import com.jblink.ledger.service.model.RejectionOutcome;
import com.jblink.ledger.service.model.TaskOutcome;
import com.jblink.ledger.service.model.Transaction;
import com.jblink.ledger.service.model.TransactionTask;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigInteger;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/**
 * Jblink {@code queue_recovery_test.go}, on the recovery's collaborators: the store (Postgres), the
 * worker executor and the rejecter.
 */
class QueueRecoveryTest {

  static final String TENANT = "tnt_recovery";
  static final Instant NOW = Instant.parse("2026-11-28T12:00:00Z");

  final QueueRecoveryStore store = mock(QueueRecoveryStore.class);
  final QueuedTransactionProcessor processor = mock(QueuedTransactionProcessor.class);
  final QueuedTransactionRejecter rejecter = mock(QueuedTransactionRejecter.class);
  final SimpleMeterRegistry meters = new SimpleMeterRegistry();
  final AtomicInteger ids = new AtomicInteger();
  final IdGenerator idGenerator = prefix -> prefix + "_copy" + ids.incrementAndGet();

  final QueuedTransactionRecoveryImpl recovery =
      new QueuedTransactionRecoveryImpl(
          store,
          processor,
          rejecter,
          mock(TenantService.class),
          properties(),
          idGenerator,
          Clock.fixed(NOW, ZoneOffset.UTC),
          meters,
          null);

  static RecoveryProperties properties() {
    return new RecoveryProperties(
        true,
        Duration.ofMinutes(30),
        Duration.ofHours(2),
        100,
        3,
        Duration.ofMinutes(2),
        Duration.ofMinutes(1),
        Duration.ofMinutes(2),
        100,
        Duration.ofMinutes(10));
  }

  static QueueRecoveryStore.StuckTransaction positive(String id) {
    return new QueueRecoveryStore.StuckTransaction(id, BigInteger.valueOf(10_000), Map.of());
  }

  static QueueRecoveryStore.StuckTransaction withAttempts(String id, BigInteger amount, int n) {
    return new QueueRecoveryStore.StuckTransaction(id, amount, Map.of("recovery_attempts", n));
  }

  @Test
  void testRecoverWithThreshold_CountsOnlySuccessfulRecoveries() {
    when(store.findStuck(NOW.minus(Duration.ofHours(1)), 100))
        .thenReturn(List.of(positive("txn_ok"), positive("txn_fail")));
    when(processor.process(any()))
        .thenAnswer(inv -> {
          TransactionTask task = inv.getArgument(0);
          return task.parentTransactionId().equals("txn_fail")
              ? TaskOutcome.failed(
                  new ResourceLockedException(ErrorCode.GEN_RESOURCE_LOCKED, "lock contention"))
              : TaskOutcome.applied(mock(Transaction.class));
        });

    RecoveryRun run =
        TenantContext.callAs(TENANT, () -> recovery.recoverBoundTenant(Duration.ofHours(1)));

    assertThat(run.recovered()).isEqualTo(1);
    assertThat(run.failed()).isEqualTo(1);
    assertThat(run.examined()).isEqualTo(2);
    assertThat(run.tenantId()).isEqualTo(TENANT);
    verify(store).recordAttempt(eq("txn_ok"), eq(1), eq("recovered"), eq(NOW));
    verify(store).recordAttempt(eq("txn_fail"), eq(1), eq("failed"), eq(NOW));
    assertThat(
            meters
                .find(QueuedTransactionRecoveryImpl.METRIC)
                .tag("outcome", "recovered")
                .counter()
                .count())
        .isEqualTo(1);
    assertThat(
            meters
                .find(QueuedTransactionRecoveryImpl.METRIC)
                .tag("outcome", "failed")
                .counter()
                .count())
        .isEqualTo(1);
  }

  @Test
  void aReplayGoesThroughTheWorkerExecutorWithAFreshQueueCopyOfTheBoundTenant() {
    when(processor.process(any())).thenReturn(TaskOutcome.applied(mock(Transaction.class)));

    assertThat(recovery.processStuck(TENANT, positive("txn_parent")))
        .isEqualTo(QueuedTransactionRecoveryImpl.Result.RECOVERED);

    verify(processor)
        .process(
            argThat(task ->
                task.tenantId().equals(TENANT)
                    && task.parentTransactionId().equals("txn_parent")
                    && task.transactionId().startsWith("txn_copy")
                    && task.attempt() == 0));
  }

  @Test
  void aReferenceAlreadyUsedCountsAsDone() {
    when(processor.process(any())).thenReturn(TaskOutcome.alreadyProcessed());

    assertThat(recovery.processStuck(TENANT, positive("txn_parent")))
        .isEqualTo(QueuedTransactionRecoveryImpl.Result.ALREADY_PROCESSED);
    verify(store).recordAttempt("txn_parent", 1, "already_processed", NOW);
  }

  @Test
  void testProcessStuckTransaction_RejectsWhenOverdraftLimitExceeded() {
    when(processor.process(any()))
        .thenReturn(
            TaskOutcome.failed(
                new ValidationException(
                    ErrorCode.TXN_INSUFFICIENT_FUNDS, FundsCheck.OVERDRAFT_LIMIT_EXCEEDED)));
    when(rejecter.reject(any(), anyString(), anyString()))
        .thenReturn(RejectionOutcome.rejected(mock(Transaction.class)));

    // reject write succeeds
    assertThat(recovery.processStuck(TENANT, positive("txn_parent")))
        .isEqualTo(QueuedTransactionRecoveryImpl.Result.REJECTED);
    verify(rejecter)
        .reject(
            argThat(task -> task.parentTransactionId().equals("txn_parent")),
            eq(FundsCheck.OVERDRAFT_LIMIT_EXCEEDED),
            eq("overdraft_limit"));
    verify(store, never()).recordAttempt(anyString(), any(Integer.class), anyString(), any());

    // reject write fails: only that failure is reported, and the row stays retryable
    when(rejecter.reject(any(), anyString(), anyString()))
        .thenThrow(new IllegalStateException("db unavailable"));
    assertThat(recovery.processStuck(TENANT, positive("txn_parent")))
        .isEqualTo(QueuedTransactionRecoveryImpl.Result.FAILED);
    verify(store, never()).recordAttempt(anyString(), any(Integer.class), anyString(), any());
  }

  @Test
  void testProcessStuckTransaction_OverdraftSentenceAloneIsNotRejected() {
    when(processor.process(any()))
        .thenReturn(
            TaskOutcome.failed(
                new IllegalStateException("upstream: transaction exceeds overdraft limit")));

    assertThat(recovery.processStuck(TENANT, positive("txn_parent")))
        .isEqualTo(QueuedTransactionRecoveryImpl.Result.FAILED);
    verify(rejecter, never()).reject(any(), anyString(), anyString());
    verify(store).recordAttempt("txn_parent", 1, "failed", NOW);
  }

  @Test
  void testProcessStuckTransaction_RejectFailureRemainsRetryable() {
    when(rejecter.reject(any(), anyString(), anyString()))
        .thenThrow(new IllegalStateException("db unavailable"));

    assertThat(recovery.processStuck(TENANT, withAttempts("txn_parent", BigInteger.TEN, 3)))
        .isEqualTo(QueuedTransactionRecoveryImpl.Result.FAILED);
    verify(rejecter).reject(any(), eq("exceeded max queued recovery attempts"), eq("max_retries"));
    verify(processor, never()).process(any());
    verify(store, never()).recordAttempt(anyString(), any(Integer.class), anyString(), any());
  }

  @Test
  void aZeroAmountIsRejectedWithoutAReplay() {
    when(rejecter.reject(any(), anyString(), anyString()))
        .thenReturn(RejectionOutcome.rejected(mock(Transaction.class)));

    assertThat(recovery.processStuck(TENANT, withAttempts("txn_zero", BigInteger.ZERO, 3)))
        .isEqualTo(QueuedTransactionRecoveryImpl.Result.REJECTED);
    verify(rejecter).reject(any(), eq("zero amount"), eq("validation"));
    verify(processor, never()).process(any());
  }

  @Test
  void attemptsAreCountedFromTheStoredMetadata() {
    when(processor.process(any()))
        .thenReturn(TaskOutcome.failed(new IllegalStateException("lock contention")));

    recovery.processStuck(TENANT, withAttempts("txn_parent", BigInteger.TEN, 2));

    verify(store).recordAttempt("txn_parent", 3, "failed", NOW);
  }

  @Test
  void aManualThresholdBelowTwoMinutesIsAValidationError() {
    assertThatThrownBy(() ->
            TenantContext.callAs(
                TENANT, () -> recovery.recoverBoundTenant(Duration.ofSeconds(119))))
        .isInstanceOfSatisfying(
            ValidationException.class,
            e -> assertThat(e.code()).isEqualTo(ErrorCode.GEN_VALIDATION_ERROR));
  }

  @Test
  void aDuplicateReferenceFromTheRejecterIsAlreadyProcessed() {
    when(rejecter.reject(any(), anyString(), anyString()))
        .thenReturn(RejectionOutcome.alreadyProcessed());
    assertThat(recovery.processStuck(TENANT, withAttempts("txn_zero", BigInteger.ZERO, 0)))
        .isEqualTo(QueuedTransactionRecoveryImpl.Result.ALREADY_PROCESSED);
  }
}
