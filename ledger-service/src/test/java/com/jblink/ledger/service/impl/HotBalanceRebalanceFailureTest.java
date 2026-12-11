package com.jblink.ledger.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.jblink.ledger.common.util.IdGenerator;
import com.jblink.ledger.service.BalanceService;
import com.jblink.ledger.service.TenantService;
import com.jblink.ledger.service.config.HotBalanceRebalanceProperties;
import com.jblink.ledger.service.config.TransactionProperties;
import com.jblink.ledger.service.lock.BalanceLocker;
import com.jblink.ledger.service.metrics.HotBalanceRebalanceMetrics;
import com.jblink.ledger.service.metrics.ShardSkewMetrics;
import com.jblink.ledger.service.model.Tenant;
import com.jblink.ledger.service.model.TenantStatus;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * The shard rebalancer job keeps going when one tenant fails, and makes the failure visible: it is
 * counted in {@value HotBalanceRebalanceMetrics#FAILURES} (10 §3: log and count, never swallow).
 */
class HotBalanceRebalanceFailureTest {

  @Test
  void aFailingTenantIsCountedAndTheOthersStillRun() {
    SimpleMeterRegistry meters = new SimpleMeterRegistry();
    HotBalanceMaintenanceSteps steps = mock(HotBalanceMaintenanceSteps.class);
    TenantService tenants = mock(TenantService.class);
    when(tenants.listAfter(any(), anyInt())).thenReturn(List.of(tenant("tnt_a"), tenant("tnt_b")));
    doCallRealMethod().when(tenants).forEachTenant(any());
    when(steps.hotBalances(anyString(), anyInt()))
        .thenThrow(new IllegalStateException("database down"))
        .thenReturn(List.of());
    HotBalanceRebalanceProperties properties =
        new HotBalanceRebalanceProperties(true, Duration.ofSeconds(30), BigDecimal.ONE, 10);

    HotBalanceServiceImpl service =
        new HotBalanceServiceImpl(
            steps,
            mock(BalanceService.class),
            tenants,
            mock(HotBalanceLocks.class),
            mock(BalanceLocker.class),
            mock(TransactionProperties.class),
            properties,
            mock(ShardSkewMetrics.class),
            new HotBalanceRebalanceMetrics(meters),
            mock(IdGenerator.class));

    assertThat(service.rebalanceAllTenants()).isZero();
    assertThat(meters.get(HotBalanceRebalanceMetrics.FAILURES).counter().count()).isEqualTo(1.0);
    assertThat(meters.get(HotBalanceRebalanceMetrics.FAILURES).tag("tenant", "tnt_a").counter())
        .isNotNull();
  }

  private static Tenant tenant(String id) {
    return new Tenant(id, id, TenantStatus.ACTIVE, Map.of(), Instant.EPOCH, "UTC");
  }
}
