package com.jblink.ledger.service.metrics;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Metrics;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * The {@value #FAILURES} counter (jledger 15, D-115.2): one per tenant whose shard rebalance run
 * failed. The job logs the failure and moves on to the next tenant, so this counter is how an
 * operator sees a rebalancer that keeps failing (10 §3: every caught error is logged and counted).
 */
@Component
public class HotBalanceRebalanceMetrics {

  public static final String FAILURES = "ledger.balance.rebalance.failures";

  private final MeterRegistry registry;

  @Autowired
  public HotBalanceRebalanceMetrics(ObjectProvider<MeterRegistry> registry) {
    this(registry.getIfAvailable(() -> Metrics.globalRegistry));
  }

  public HotBalanceRebalanceMetrics(MeterRegistry registry) {
    this.registry = registry;
  }

  /**
   * Counts one failed rebalance run of {@code tenantId}. The job runs outside any tenant binding,
   * so the tenant tag is set here ({@link TenantTagMeterFilter} still drops it unless enabled).
   */
  public void failed(String tenantId) {
    registry
        .counter(LedgerMetrics.checked(FAILURES), LedgerMetrics.TENANT_TAG, tenantId)
        .increment();
  }
}
