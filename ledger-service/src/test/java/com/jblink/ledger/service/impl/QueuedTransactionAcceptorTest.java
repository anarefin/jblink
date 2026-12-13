package com.jblink.ledger.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.ServiceUnavailableException;
import com.jblink.ledger.common.util.IdGenerator;
import com.jblink.ledger.service.QueueBackpressure;
import com.jblink.ledger.service.config.QueuedSaveProperties;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * 04 §9 (Jblink {@code transaction.go:44}): at most {@code ledger.queue.max-concurrent-saves}
 * queued saves run at once per process; a request that cannot get a slot within {@code
 * save-wait-timeout} is refused with 503 {@code QUEUE_BACKPRESSURE} and saves nothing.
 */
class QueuedTransactionAcceptorTest {

  private final QueuedTransactionWriter writer = mock(QueuedTransactionWriter.class);
  private final IdGenerator ids = mock(IdGenerator.class);
  private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
  private final CountDownLatch release = new CountDownLatch(1);

  @AfterEach
  void unblock() {
    release.countDown();
  }

  @Test
  void aSaveThatFindsNoFreeSlotIsRefusedWith503AndCounted() throws Exception {
    QueuedTransactionAcceptor acceptor = acceptor(1, Duration.ofMillis(100));
    CountDownLatch saving = new CountDownLatch(1);
    when(writer.persistLegs(anyList(), anyList()))
        .thenAnswer(invocation -> {
          saving.countDown();
          release.await(10, TimeUnit.SECONDS);
          return List.of();
        });
    CompletableFuture<?> holder = CompletableFuture.runAsync(() -> acceptor.acceptLegs(List.of()));
    assertThat(saving.await(5, TimeUnit.SECONDS)).isTrue();

    assertThatThrownBy(() -> acceptor.acceptLegs(List.of()))
        .isInstanceOfSatisfying(
            ServiceUnavailableException.class,
            e -> assertThat(e.code()).isEqualTo(ErrorCode.QUEUE_BACKPRESSURE));

    verify(writer, times(1)).persistLegs(anyList(), anyList());
    assertThat(rejected()).isEqualTo(1.0);

    release.countDown();
    holder.get(5, TimeUnit.SECONDS);
  }

  @Test
  void theSlotIsReleasedAfterASaveEvenWhenItFails() {
    QueuedTransactionAcceptor acceptor = acceptor(1, Duration.ofMillis(100));
    when(writer.persistLegs(anyList(), anyList()))
        .thenThrow(new IllegalStateException("boom"))
        .thenReturn(List.of());

    assertThatThrownBy(() -> acceptor.acceptLegs(List.of()))
        .isInstanceOf(IllegalStateException.class);
    assertThat(acceptor.acceptLegs(List.of())).isEmpty();

    assertThat(rejected()).isZero();
  }

  @Test
  void anInterruptedWaitIsRefusedWith503AndKeepsTheInterruptFlag() throws Exception {
    QueuedTransactionAcceptor acceptor = acceptor(1, Duration.ofSeconds(5));
    CountDownLatch saving = new CountDownLatch(1);
    when(writer.persistLegs(anyList(), anyList()))
        .thenAnswer(invocation -> {
          saving.countDown();
          release.await(10, TimeUnit.SECONDS);
          return List.of();
        });
    CompletableFuture<?> holder = CompletableFuture.runAsync(() -> acceptor.acceptLegs(List.of()));
    assertThat(saving.await(5, TimeUnit.SECONDS)).isTrue();

    Thread.currentThread().interrupt();
    try {
      assertThatThrownBy(() -> acceptor.acceptLegs(List.of()))
          .isInstanceOfSatisfying(
              ServiceUnavailableException.class,
              e -> assertThat(e.code()).isEqualTo(ErrorCode.QUEUE_BACKPRESSURE));
      assertThat(Thread.currentThread().isInterrupted()).isTrue();
    } finally {
      Thread.interrupted();
    }
    verify(writer, times(1)).persistLegs(anyList(), anyList());

    release.countDown();
    holder.get(5, TimeUnit.SECONDS);
  }

  @Test
  void aRefusalByAdmissionTakesNoSlot() {
    EnqueueAdmission admission = mock(EnqueueAdmission.class);
    doThrow(new ServiceUnavailableException(ErrorCode.QUEUE_BACKPRESSURE, "pending"))
        .when(admission)
        .check();
    QueuedTransactionAcceptor acceptor = acceptor(admission, 1, Duration.ofMillis(100));

    assertThatThrownBy(() -> acceptor.acceptLegs(List.of()))
        .isInstanceOf(ServiceUnavailableException.class);

    verify(writer, never()).persistLegs(anyList(), anyList());
    assertThat(rejected()).isZero();
  }

  @Test
  void theSettingsAreValidated() {
    assertThatThrownBy(() -> new QueuedSaveProperties(0, Duration.ofSeconds(2)))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("max-concurrent-saves");
    assertThatThrownBy(() -> new QueuedSaveProperties(1, Duration.ofSeconds(-1)))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("save-wait-timeout");
  }

  private double rejected() {
    Counter counter =
        meters
            .find(QueueBackpressure.REJECTED_METRIC)
            .tag("queue", QueueBackpressure.QUEUE_TAG)
            .tag("reason", "save_slots")
            .counter();
    return counter == null ? 0 : counter.count();
  }

  private QueuedTransactionAcceptor acceptor(int slots, Duration wait) {
    return acceptor(mock(EnqueueAdmission.class), slots, wait);
  }

  private QueuedTransactionAcceptor acceptor(EnqueueAdmission admission, int slots, Duration wait) {
    when(ids.next("txn")).thenReturn("txn_1");
    return new QueuedTransactionAcceptor(
        mock(TransactionPreparer.class),
        mock(IndicatorResolver.class),
        writer,
        mock(TransactionReplays.class),
        ids,
        Clock.systemUTC(),
        admission,
        new QueuedSaveProperties(slots, wait),
        meters);
  }
}
