package com.jblink.ledger.service.impl;

import static org.assertj.core.api.Assertions.assertThat;

import com.jblink.ledger.ServiceTestApplication;
import com.jblink.ledger.common.enums.TransactionStatus;
import com.jblink.ledger.service.config.CoalescingProperties;
import com.jblink.ledger.service.model.Transaction;
import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import io.micrometer.core.instrument.MeterRegistry;
import java.math.BigInteger;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

/**
 * The same queued workloads under each coalescing setting (D-6, 09 §1.1; Jblink {@code
 * TestBatchReferenceCheckEnabled}): processed task by task in partition order, with ticket 15's
 * first-try rejections, they end in identical rows and balances whether coalescing is on, off, or
 * checks references one by one.
 */
abstract class CoalescingModesIT extends CoalescingSupport {

  @Autowired CoalescingProperties properties;
  @Autowired MeterRegistry meters;

  abstract boolean expectBatches();

  // Funds run out part-way: the one that no longer fits is rejected, the later smaller one
  // applies, and a hot destination collects the rest.
  @Test
  void aMixedWorkloadEndsTheSameWay() {
    tenant(Map.of());
    double before = successfulBatches();
    String src = funded("100");
    String dst = balance();
    String other = funded("5");
    List<Transaction> parents =
        List.of(
            queue(txn("30", src, dst)),
            queue(txn("50", src, dst)),
            queue(txn("40", src, dst)),
            queue(txn("10", src, balance())),
            queue(txn("5", other, dst)));

    parents.forEach(this::settle);

    assertThat(parents.stream().map(this::copyStatus).toList())
        .containsExactly(
            TransactionStatus.APPLIED,
            TransactionStatus.APPLIED,
            TransactionStatus.REJECTED,
            TransactionStatus.APPLIED,
            TransactionStatus.APPLIED);
    assertThat(balanceOf(src)).isEqualTo(BigInteger.valueOf(1000));
    assertThat(balanceOf(dst)).isEqualTo(BigInteger.valueOf(8500));
    assertThat(balanceOf(other)).isEqualTo(BigInteger.ZERO);
    assertThat(successfulBatches() > before).isEqualTo(expectBatches());
  }

  // Ticket 16: with queued checks on, the same debits pass or fail in either mode.
  @Test
  void queuedChecksEndTheSameWay() {
    tenant(Map.of("enable_queued_checks", true));
    String src = funded("100");
    String dst = balance();
    List<Transaction> parents =
        List.of(queue(txn("30", src, dst)), queue(txn("30", src, dst)), queue(txn("30", src, dst)));

    parents.forEach(this::settle);

    assertThat(parents.stream().map(this::copyStatus).toList())
        .containsOnly(TransactionStatus.APPLIED);
    assertThat(balanceOf(src)).isEqualTo(BigInteger.valueOf(1000));
  }

  private double successfulBatches() {
    return meters
        .find(QueuedBatchApplier.BATCH_TOTAL_METRIC)
        .tag("result", "success")
        .counters()
        .stream()
        .mapToDouble(c -> c.count())
        .sum();
  }

  @SpringBootTest(
      classes = ServiceTestApplication.class,
      properties = {"spring.flyway.enabled=false", "ledger.tenancy.master-key-bcrypt-cost=4"})
  @Import({LedgerContainersConfiguration.class, CoalescingSupport.Policy.class})
  static class EnabledIT extends CoalescingModesIT {
    @Override
    boolean expectBatches() {
      assertThat(properties.coalesces()).isTrue();
      assertThat(properties.batchSize()).isEqualTo(1000);
      return true;
    }
  }

  @SpringBootTest(
      classes = ServiceTestApplication.class,
      properties = {
        "spring.flyway.enabled=false",
        "ledger.tenancy.master-key-bcrypt-cost=4",
        "ledger.transaction.enable-coalescing=false"
      })
  @Import({LedgerContainersConfiguration.class, CoalescingSupport.Policy.class})
  static class DisabledIT extends CoalescingModesIT {
    @Override
    boolean expectBatches() {
      assertThat(properties.coalesces()).isFalse();
      return false;
    }
  }

  @SpringBootTest(
      classes = ServiceTestApplication.class,
      properties = {
        "spring.flyway.enabled=false",
        "ledger.tenancy.master-key-bcrypt-cost=4",
        "ledger.transaction.disable-batch-reference-check=true",
        "ledger.transaction.batch-size=3"
      })
  @Import({LedgerContainersConfiguration.class, CoalescingSupport.Policy.class})
  static class PerReferenceCheckIT extends CoalescingModesIT {
    @Override
    boolean expectBatches() {
      assertThat(properties.disableBatchReferenceCheck()).isTrue();
      return true;
    }
  }
}
