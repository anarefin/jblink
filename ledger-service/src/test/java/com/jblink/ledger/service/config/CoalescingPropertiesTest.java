package com.jblink.ledger.service.config;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/**
 * {@code ledger.transaction} coalescing settings (09 §1.1, D-6; Jblink {@code
 * TestQueuedCoalescingBatchSize_Coverage}).
 */
class CoalescingPropertiesTest {

  private final ApplicationContextRunner runner =
      new ApplicationContextRunner().withUserConfiguration(CoalescingConfiguration.class);

  @Test
  void coalescingIsOnWithBatchesOf1000ByDefault() {
    runner.run(context -> {
      CoalescingProperties p = context.getBean(CoalescingProperties.class);
      assertThat(p.enableCoalescing()).isTrue();
      assertThat(p.batchSize()).isEqualTo(1000);
      assertThat(p.disableBatchReferenceCheck()).isFalse();
      assertThat(p.coalesces()).isTrue();
    });
  }

  @Test
  void switchedOffItIsHonoured() {
    runner
        .withPropertyValues("ledger.transaction.enable-coalescing=false")
        .run(context ->
            assertThat(context.getBean(CoalescingProperties.class).coalesces()).isFalse());
  }

  @Test
  void aBatchSizeOfOneNeverCoalescesAndTheCapIsAllowed() {
    runner
        .withPropertyValues("ledger.transaction.batch-size=1")
        .run(context ->
            assertThat(context.getBean(CoalescingProperties.class).coalesces()).isFalse());
    runner
        .withPropertyValues("ledger.transaction.batch-size=10000")
        .run(context -> assertThat(context).hasNotFailed());
  }

  @Test
  void aBatchSizeAboveTheHardCapFailsStartUp() {
    runner
        .withPropertyValues("ledger.transaction.batch-size=10001")
        .run(context ->
            assertThat(context)
                .hasFailed()
                .getFailure()
                .rootCause()
                .hasMessageContaining("batch-size must be <= 10000"));
  }
}
