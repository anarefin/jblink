package com.jblink.ledger.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.reset;

import com.jblink.ledger.common.enums.TransactionStatus;
import com.jblink.ledger.persistence.repository.CoalescingRepository;
import com.jblink.ledger.service.QueuedTransactionRecovery;
import com.jblink.ledger.service.ServiceTestApplication;
import com.jblink.ledger.service.model.RecoveryRun;
import com.jblink.ledger.service.model.Transaction;
import com.jblink.ledger.testsupport.IsolatedDatabase;
import com.jblink.ledger.testsupport.MutableClock;
import io.micrometer.core.instrument.MeterRegistry;
import java.math.BigInteger;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

/**
 * Coalescing with ticket 17's recovery (04 §3.5 step 8, §6): recovery replays stuck QUEUED rows
 * through the processor, which tries a batch before the single path (Jblink {@code
 * TestProcessStuckTransaction_UsesCoalescingBeforeDirectReplay}), and a worker that died mid-batch
 * is recovered with every transaction applied exactly once. Recovery covers the whole ledger, so
 * each test runs against a database of its own.
 */
@SpringBootTest(
    classes = ServiceTestApplication.class,
    properties = {"spring.flyway.enabled=false"})
@Import({IsolatedDatabase.class, CoalescingSupport.Policy.class, CoalescingRecoveryIT.Clocks.class})
@DirtiesContext(classMode = DirtiesContext.ClassMode.BEFORE_EACH_TEST_METHOD)
class CoalescingRecoveryIT extends CoalescingSupport {

  @TestConfiguration(proxyBeanMethods = false)
  static class Clocks {
    @Bean
    @Primary
    MutableClock testClock() {
      return new MutableClock(Instant.now());
    }
  }

  @MockitoSpyBean CoalescingRepository coalescing;
  @Autowired QueuedTransactionRecovery recovery;
  @Autowired MutableClock clock;
  @Autowired MeterRegistry meters;

  @BeforeEach
  void setUp() {
    reset(coalescing);
    clock.set(Instant.now());
    fixtures(false);
  }

  // TestProcessStuckTransaction_UsesCoalescingBeforeDirectReplay.
  @Test
  void recoveryReplaysStuckRowsAsOneBatch() {
    String src = balance();
    String dst = balance();
    List<Transaction> parents =
        List.of(
            queue(txn("1", src, dst).allowOverdraft()),
            queue(txn("2", src, dst).allowOverdraft()),
            queue(txn("3", src, dst).allowOverdraft()));
    double batches = batches("success");

    clock.advance(Duration.ofMinutes(10));
    RecoveryRun run = recovery.recover(Duration.ofMinutes(5));

    assertThat(run.failed()).isZero();
    assertThat(batches("success")).isEqualTo(batches + 1);
    assertThat(parents.stream().map(this::copyStatus).toList())
        .containsOnly(TransactionStatus.APPLIED);
    assertThat(balanceOf(dst)).isEqualTo(BigInteger.valueOf(600));
    assertThat(recovery.recover(Duration.ofMinutes(5)).examined()).isZero();
  }

  // TestProcessStuckTransaction_FallsBackToDirectReplayWhenBatchNotHandled: with no sibling to
  // batch, recovery replays the stuck row on the single path and still counts it recovered.
  @Test
  void recoveryFallsBackToTheSinglePathWhenNoBatchForms() {
    String src = balance();
    String dst = balance();
    Transaction stuck = queue(txn("4", src, dst).allowOverdraft());
    double success = batches("success");
    double skipped = batches("skipped");

    clock.advance(Duration.ofMinutes(10));
    RecoveryRun run = recovery.recover(Duration.ofMinutes(5));

    assertThat(run.recovered()).isEqualTo(1);
    assertThat(run.failed()).isZero();
    assertThat(batches("skipped")).isEqualTo(skipped + 1);
    assertThat(batches("success")).isEqualTo(success);
    assertThat(copyStatus(stuck)).isEqualTo(TransactionStatus.APPLIED);
    assertThat(balanceOf(dst)).isEqualTo(BigInteger.valueOf(400));
  }

  // A worker that dies mid-batch commits nothing; recovery later applies each row once, and the
  // redelivered tasks find their children.
  @Test
  void aBatchKilledMidWayIsRecoveredOnceWithoutDoubleApplying() {
    String src = balance();
    String dst = balance();
    Transaction leader = queue(txn("1", src, dst).allowOverdraft());
    Transaction second = queue(txn("2", src, dst).allowOverdraft());
    Transaction third = queue(txn("3", src, dst).allowOverdraft());
    doAnswer(
            invocation -> {
              invocation.callRealMethod();
              throw new QueuedCoalescingIT.WorkerKilled();
            })
        .when(coalescing)
        .updateBalances(any());
    assertThatThrownBy(() -> process(leader)).isInstanceOf(QueuedCoalescingIT.WorkerKilled.class);
    reset(coalescing);
    assertThat(balanceOf(dst)).isEqualTo(BigInteger.ZERO);

    clock.advance(Duration.ofMinutes(10));
    RecoveryRun run = recovery.recover(Duration.ofMinutes(5));

    assertThat(run.failed()).isZero();
    assertThat(List.of(leader, second, third).stream().map(this::copyStatus).toList())
        .containsOnly(TransactionStatus.APPLIED);
    assertThat(balanceOf(dst)).isEqualTo(BigInteger.valueOf(600));
    assertThat(process(leader).kind())
        .isEqualTo(com.jblink.ledger.service.model.TaskOutcome.Kind.ALREADY_PROCESSED);
    assertThat(process(third).kind())
        .isEqualTo(com.jblink.ledger.service.model.TaskOutcome.Kind.ALREADY_PROCESSED);
    assertThat(balanceOf(dst)).isEqualTo(BigInteger.valueOf(600));
  }

  private double batches(String result) {
    return meters
        .find(QueuedBatchApplier.BATCH_TOTAL_METRIC)
        .tag("result", result)
        .counters()
        .stream()
        .mapToDouble(c -> c.count())
        .sum();
  }
}
