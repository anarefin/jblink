package com.jblink.ledger.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.jblink.ledger.common.util.IdGenerator;
import com.jblink.ledger.service.BalanceService;
import com.jblink.ledger.service.config.HotBalanceRebalanceProperties;
import com.jblink.ledger.service.config.TransactionProperties;
import com.jblink.ledger.service.lock.BalanceLocker;
import com.jblink.ledger.service.metrics.HotBalanceRebalanceMetrics;
import com.jblink.ledger.service.metrics.ShardSkewMetrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The shard rebalancer job survives a failed run and makes the failure visible: it is counted in
 * {@value HotBalanceRebalanceMetrics#FAILURES} (10 §3: log and count, never swallow), and the next
 * run goes ahead.
 */
class HotBalanceRebalanceFailureTest {

  @Test
  void aFailedRunIsCountedAndTheNextRunStillRuns() {
    SimpleMeterRegistry meters = new SimpleMeterRegistry();
    HotBalanceMaintenanceSteps steps = mock(HotBalanceMaintenanceSteps.class);
    when(steps.hotBalances(anyString(), anyInt()))
        .thenThrow(new IllegalStateException("database down"))
        .thenReturn(List.of());
    HotBalanceRebalanceProperties properties =
        new HotBalanceRebalanceProperties(true, Duration.ofSeconds(30), BigDecimal.ONE, 10);

    HotBalanceServiceImpl service =
        new HotBalanceServiceImpl(
            steps,
            mock(BalanceService.class),
            mock(HotBalanceLocks.class),
            mock(BalanceLocker.class),
            mock(TransactionProperties.class),
            properties,
            mock(ShardSkewMetrics.class),
            new HotBalanceRebalanceMetrics(meters),
            mock(IdGenerator.class));

    assertThat(service.rebalance()).isZero();
    assertThat(meters.get(HotBalanceRebalanceMetrics.FAILURES).counter().count()).isEqualTo(1.0);

    assertThat(service.rebalance()).isZero();
    assertThat(meters.get(HotBalanceRebalanceMetrics.FAILURES).counter().count()).isEqualTo(1.0);
  }
}
