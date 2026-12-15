package com.jblink.ledger.service.impl;

import static org.assertj.core.api.Assertions.assertThat;

import com.jblink.ledger.common.enums.TransactionStatus;
import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.ResourceLockedException;
import com.jblink.ledger.service.InProcessBalanceLocker;
import com.jblink.ledger.service.ServiceTestApplication;
import com.jblink.ledger.service.model.TaskOutcome;
import com.jblink.ledger.service.model.Transaction;
import com.jblink.ledger.testsupport.LedgerContainers;
import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import io.micrometer.core.instrument.MeterRegistry;
import java.math.BigInteger;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

/**
 * The batch path's lock and lane rules (spec §5, §6; quirk 5): a batch whose locks time out ends
 * the task with the single path's lock-contention error after that one wait, and a hot-lane job
 * batches even when coalescing is off.
 */
abstract class QueuedBatchLockIT extends CoalescingSupport {

  @Autowired InProcessBalanceLocker locker;
  @Autowired MeterRegistry meters;

  @BeforeEach
  void setUp() {
    fixtures(false);
  }

  double batches(String result) {
    return meters
        .find(QueuedBatchApplier.BATCH_TOTAL_METRIC)
        .tag("result", result)
        .counters()
        .stream()
        .mapToDouble(c -> c.count())
        .sum();
  }

  /** Sets {@code meta_data.queue_lane} on a stored parent, as the accept path saves it. */
  static void saveLane(Transaction parent, String lane) {
    String sql =
        "UPDATE ledger.transactions SET meta_data = COALESCE(meta_data, '{}'::jsonb)"
            + " || jsonb_build_object('queue_lane', ?::text) WHERE transaction_id = ?";
    try (Connection c = LedgerContainers.superuserConnection();
        PreparedStatement ps = c.prepareStatement(sql)) {
      ps.setString(1, lane);
      ps.setString(2, parent.transactionId());
      assertThat(ps.executeUpdate()).isOne();
    } catch (SQLException e) {
      throw new IllegalStateException(e);
    }
  }

  @SpringBootTest(
      classes = ServiceTestApplication.class,
      properties = {"spring.flyway.enabled=false"})
  @Import({LedgerContainersConfiguration.class, CoalescingSupport.Policy.class})
  static class CoalescingOnIT extends QueuedBatchLockIT {

    // Quirk 5: the batch's lock wait timing out is the task's lock contention; the leader is not
    // tried again alone (which would wait a second time), and nothing is written.
    @Test
    void aBatchLockTimeoutIsOneContentionWithNoSecondWait() {
      String src = balance();
      String dst = balance();
      Transaction leader = queue(txn("1", src, dst).allowOverdraft());
      Transaction sibling = queue(txn("2", src, dst).allowOverdraft());
      double failures = batches("failure");
      locker.refuseNext();

      TaskOutcome outcome = process(leader);

      assertThat(outcome.kind()).isEqualTo(TaskOutcome.Kind.FAILED);
      assertThat(outcome.failure())
          .isInstanceOfSatisfying(
              ResourceLockedException.class,
              e -> assertThat(e.code()).isEqualTo(ErrorCode.GEN_RESOURCE_LOCKED));
      assertThat(copyStatus(leader)).isNull();
      assertThat(copyStatus(sibling)).isNull();
      assertThat(get(src).version()).isEqualTo(1);
      assertThat(batches("failure")).isEqualTo(failures + 1);
    }

    // Review fix: when the batch also locks other pairs' balances (source scope), a timeout may be
    // a
    // sibling's busy balance, so the leader falls back to the single path instead of failing.
    @Test
    void aBatchLockTimeoutOverOtherPairsFallsBackToTheLeaderAlone() {
      String src = balance();
      String dst = balance();
      String other = balance();
      Transaction leader = queue(txn("1", src, dst).allowOverdraft());
      Transaction sibling = queue(txn("2", src, other).allowOverdraft());
      locker.refuseNext();

      TaskOutcome outcome = process(leader);

      assertThat(outcome.kind()).isEqualTo(TaskOutcome.Kind.APPLIED);
      assertThat(copyStatus(sibling)).isNull();
      assertThat(balanceOf(dst)).isEqualTo(BigInteger.valueOf(100));
    }

    // Other batch failures still fall back to the single path (unchanged).
    @Test
    void theNextTryAppliesTheBatch() {
      String src = balance();
      String dst = balance();
      Transaction leader = queue(txn("1", src, dst).allowOverdraft());
      Transaction sibling = queue(txn("2", src, dst).allowOverdraft());
      locker.refuseNext();
      assertThat(process(leader).kind()).isEqualTo(TaskOutcome.Kind.FAILED);

      assertThat(process(leader).kind()).isEqualTo(TaskOutcome.Kind.APPLIED);
      assertThat(copyStatus(sibling)).isEqualTo(TransactionStatus.APPLIED);
      assertThat(balanceOf(dst)).isEqualTo(BigInteger.valueOf(300));
    }
  }

  @SpringBootTest(
      classes = ServiceTestApplication.class,
      properties = {"spring.flyway.enabled=false", "ledger.transaction.enable-coalescing=false"})
  @Import({
    LedgerContainersConfiguration.class,
    CoalescingSupport.Policy.class,
    QueuedBatchLockIT.HotLaneOn.class
  })
  static class CoalescingOffIT extends QueuedBatchLockIT {

    // Spec §6: a job from the hot-lane worker batches its siblings with coalescing off.
    @Test
    void aHotLaneJobBatchesWithCoalescingOff() {
      String src = balance();
      String dst = balance();
      Transaction leader = queue(txn("1", src, dst).allowOverdraft());
      Transaction sibling = queue(txn("2", src, dst).allowOverdraft());
      double success = batches("success");

      TaskOutcome outcome = processor.process(task(leader), true);

      assertThat(outcome.kind()).isEqualTo(TaskOutcome.Kind.APPLIED);
      assertThat(copyStatus(sibling)).isEqualTo(TransactionStatus.APPLIED);
      assertThat(balanceOf(dst)).isEqualTo(BigInteger.valueOf(300));
      assertThat(batches("success")).isEqualTo(success + 1);
    }

    // A parent saved on the hot lane batches whoever runs it (a recovery replay included).
    @Test
    void aParentSavedOnTheHotLaneBatchesWithCoalescingOff() {
      String src = balance();
      String dst = balance();
      Transaction leader = queue(txn("1", src, dst).allowOverdraft());
      Transaction sibling = queue(txn("2", src, dst).allowOverdraft());
      saveLane(leader, "hot");

      assertThat(process(leader).kind()).isEqualTo(TaskOutcome.Kind.APPLIED);

      assertThat(copyStatus(sibling)).isEqualTo(TransactionStatus.APPLIED);
    }

    // A normal job still applies alone when coalescing is off (D-6).
    @Test
    void aNormalJobAppliesAloneWithCoalescingOff() {
      String src = balance();
      String dst = balance();
      Transaction leader = queue(txn("1", src, dst).allowOverdraft());
      Transaction sibling = queue(txn("2", src, dst).allowOverdraft());
      saveLane(leader, "normal");

      assertThat(processor.process(task(leader), false).kind()).isEqualTo(TaskOutcome.Kind.APPLIED);

      assertThat(copyStatus(sibling)).isNull();
      assertThat(balanceOf(dst)).isEqualTo(BigInteger.valueOf(100));
    }
  }

  /** A resolver standing in for the queue module's with {@code hot-lane.enabled=true}. */
  @org.springframework.boot.test.context.TestConfiguration
  static class HotLaneOn {
    @org.springframework.context.annotation.Bean
    com.jblink.ledger.service.QueueLaneResolver hotLaneOnResolver() {
      return (source, destination, currency) -> com.jblink.ledger.service.domain.QueueLane.NORMAL;
    }
  }

  @SpringBootTest(
      classes = ServiceTestApplication.class,
      properties = {"spring.flyway.enabled=false", "ledger.transaction.enable-coalescing=false"})
  @Import({LedgerContainersConfiguration.class, CoalescingSupport.Policy.class})
  static class CoalescingAndHotLaneOffIT extends QueuedBatchLockIT {

    // Review fix (D-6): with the hot lane off too, a lane saved as hot earlier no longer batches,
    // so turning coalescing off stops every batch.
    @Test
    void aParentSavedOnTheHotLaneAppliesAloneOnceTheHotLaneIsOff() {
      String src = balance();
      String dst = balance();
      Transaction leader = queue(txn("1", src, dst).allowOverdraft());
      Transaction sibling = queue(txn("2", src, dst).allowOverdraft());
      saveLane(leader, "hot");

      assertThat(process(leader).kind()).isEqualTo(TaskOutcome.Kind.APPLIED);

      assertThat(copyStatus(sibling)).isNull();
      assertThat(balanceOf(dst)).isEqualTo(BigInteger.valueOf(100));
    }
  }
}
