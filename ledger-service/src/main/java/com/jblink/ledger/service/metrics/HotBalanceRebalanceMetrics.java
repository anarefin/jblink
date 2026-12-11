package com.jblink.ledger.service.metrics;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Metrics;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * The {@value #FAILURES} counter (jledger 15, D-115.2): one per failed shard rebalance run. The job
 * logs the failure and runs again on its next tick, so this counter is how an operator sees a
 * rebalancer that keeps failing (10 §3: every caught error is logged and counted).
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

  /** Counts one failed rebalance run. */
  public void failed() {
    registry.counter(LedgerMetrics.checked(FAILURES)).increment();
  }
}
