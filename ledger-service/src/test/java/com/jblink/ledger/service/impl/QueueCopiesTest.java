package com.jblink.ledger.service.impl;

import static org.assertj.core.api.Assertions.assertThat;

import com.jblink.ledger.common.enums.TransactionStatus;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 03 §1 and Jblink {@code createQueueCopy} ({@code transaction_queue.go:435}). */
class QueueCopiesTest {

  static final Instant NOW = Instant.parse("2026-01-02T03:04:05Z");

  @Test
  void theQueuedParentPointsAtItself() {
    PreparedTransaction parent = QueueCopies.markedAsQueuedParent(parent(Map.of("inflight", true)));

    assertThat(parent.metaData())
        .containsEntry("QUEUED_PARENT_TRANSACTION", "txn_parent")
        .containsEntry("inflight", true);
    assertThat(parent.reference()).isEqualTo("ref");
  }

  @Test
  void theQueueCopyHasItsOwnIdentity() {
    PreparedTransaction parent = QueueCopies.markedAsQueuedParent(parent(Map.of()));

    PreparedTransaction copy = QueueCopies.of(parent, "txn_copy");

    assertThat(copy.transactionId()).isEqualTo("txn_copy");
    assertThat(copy.parentTransaction()).isEqualTo("txn_parent");
    assertThat(copy.reference()).isEqualTo("ref_q");
    assertThat(copy.preciseAmount()).isEqualTo(parent.preciseAmount());
    assertThat(copy.source()).isEqualTo("bln_src");
    assertThat(copy.destination()).isEqualTo("bln_dst");
  }

  // TestCreateQueueCopyDoesNotShareMetadata.
  @Test
  void theQueueCopyDoesNotShareMetadata() {
    Map<String, Object> original = new LinkedHashMap<>(Map.of("inflight", true));
    PreparedTransaction parent = parent(original);

    PreparedTransaction copy = QueueCopies.of(parent, "txn_copy");
    Map<String, Object> copied = new LinkedHashMap<>(copy.metaData());
    copied.put("recovery_attempts", 1);
    original.put("recovery_attempts", 2);

    assertThat(copy.metaData()).isNotSameAs(parent.metaData()).containsEntry("inflight", true);
    assertThat(parent.metaData()).doesNotContainKey("recovery_attempts");
    assertThat(copy.metaData()).doesNotContainKey("recovery_attempts");
  }

  // 03 §2 worker mapping (Jblink transaction_execution.go:199-208).
  @Test
  void theWorkerMapsQueuedToAppliedOrInflight() {
    assertThat(QueueCopies.workerStatus(TransactionStatus.QUEUED, false))
        .isEqualTo(TransactionStatus.APPLIED);
    assertThat(QueueCopies.workerStatus(TransactionStatus.SCHEDULED, false))
        .isEqualTo(TransactionStatus.APPLIED);
    assertThat(QueueCopies.workerStatus(TransactionStatus.VOID, false))
        .isEqualTo(TransactionStatus.VOID);
    assertThat(QueueCopies.workerStatus(TransactionStatus.QUEUED, true))
        .isEqualTo(TransactionStatus.INFLIGHT);
    assertThat(QueueCopies.workerStatus(TransactionStatus.VOID, true))
        .isEqualTo(TransactionStatus.INFLIGHT);
  }

  @Test
  void theAppliedCopyCarriesTheMappedStatus() {
    PreparedTransaction parent = QueueCopies.markedAsQueuedParent(parent(Map.of()));

    PreparedTransaction copy = QueueCopies.applied(parent, "txn_copy");

    assertThat(copy.status()).isEqualTo(TransactionStatus.APPLIED);
    assertThat(copy.reference()).isEqualTo("ref_q");
    assertThat(copy.parentTransaction()).isEqualTo("txn_parent");
    assertThat(copy.metaData()).containsEntry("QUEUED_PARENT_TRANSACTION", "txn_parent");
  }

  private static PreparedTransaction parent(Map<String, Object> metaData) {
    return new PreparedTransaction(
        "txn_parent",
        null,
        "ref",
        new BigDecimal("1"),
        BigInteger.valueOf(100),
        100,
        "USD",
        "d",
        "bln_src",
        "bln_dst",
        false,
        BigDecimal.ZERO,
        false,
        false,
        false,
        TransactionStatus.QUEUED,
        "hash",
        NOW,
        NOW,
        null,
        null,
        null,
        metaData);
  }
}
