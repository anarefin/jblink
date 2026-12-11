package com.jblink.ledger.service.impl;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.jblink.ledger.persistence.repository.LedgerEventRepository;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.Ordered;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * The event buffer around a commit: an event emitted after the buffer was written is never dropped
 * silently. Emitted while the commit is still writing (a later {@code beforeCommit}), it is written
 * at once in the same transaction; emitted after that, it fails loudly.
 */
class LedgerEventLogTest {

  final LedgerEventRepository repository = mock(LedgerEventRepository.class);
  final AtomicLong ids = new AtomicLong();
  final LedgerEventLog log =
      new LedgerEventLog(repository, prefix -> prefix + "_" + new UUID(0, ids.incrementAndGet()));

  @BeforeEach
  void startSynchronization() {
    TransactionSynchronizationManager.initSynchronization();
    when(repository.claimKey(anyString(), anyLong())).thenReturn(true);
  }

  @AfterEach
  void clearSynchronization() {
    TransactionSynchronizationManager.clearSynchronization();
  }

  @Test
  void anEventEmittedByALaterBeforeCommitIsWrittenInTheSameTransaction() {
    log.emit("a", "agg", "1", "k1", Map.of());
    TransactionSynchronizationManager.registerSynchronization(
        new TransactionSynchronization() {
          @Override
          public int getOrder() {
            return Ordered.LOWEST_PRECEDENCE;
          }

          @Override
          public void beforeCommit(boolean readOnly) {
            log.emit("b", "agg", "2", "k2", Map.of());
          }
        });

    commit();

    verify(repository).insert(any(), eq(1L), eq("a"), eq("agg"), eq("1"), any());
    verify(repository).insert(any(), eq(1L), eq("b"), eq("agg"), eq("2"), any());
  }

  @Test
  void anEventEmittedAfterTheCommitWroteFailsLoudly() {
    log.emit("a", "agg", "1", "k1", Map.of());
    commit();

    assertThatThrownBy(() -> log.emit("late", "agg", "3", "k3", Map.of()))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("late");
    verify(repository, never()).insert(any(), anyLong(), eq("late"), any(), any(), any());
  }

  @Test
  void eventIdsComeFromTheIdGenerator() {
    log.emit("a", "agg", "1", "k1", Map.of());
    commit();

    verify(repository).insert(eq(new UUID(0, 1)), eq(1L), eq("a"), any(), any(), any());
  }

  /** Runs the commit callbacks in order, as the transaction manager does. */
  private static void commit() {
    List<TransactionSynchronization> syncs =
        TransactionSynchronizationManager.getSynchronizations();
    for (TransactionSynchronization s : syncs) {
      s.beforeCommit(false);
    }
    for (TransactionSynchronization s : syncs) {
      s.beforeCompletion();
    }
    for (TransactionSynchronization s : syncs) {
      s.afterCommit();
    }
  }
}
