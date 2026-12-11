package com.jblink.ledger.service.metrics;

import com.jblink.ledger.service.domain.TenantBalanceKey;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Metrics;
import java.math.BigDecimal;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * The {@value #SKEW} gauge (jledger 15, D-115.2; ticket 18's dashboards): per hot balance, tagged
 * {@code balance_id} (and the tenant, per {@link LedgerMetrics}), the shard skew {@code (max - min)
 * / mean} of its shards' available amounts as the rebalancer last saw it: 0 when level. Only hot
 * balances are tagged, and there are few of them by design.
 */
@Component
public class ShardSkewMetrics {

  public static final String SKEW = "ledger.balance.shard.skew";

  private final MeterRegistry registry;
  private final Map<TenantBalanceKey, AtomicReference<Double>> skews = new ConcurrentHashMap<>();

  public ShardSkewMetrics(ObjectProvider<MeterRegistry> registry) {
    this.registry = registry.getIfAvailable(() -> Metrics.globalRegistry);
  }

  /** Records {@code skew} for {@code balanceId} of the bound tenant. */
  public void record(String tenantId, String balanceId, BigDecimal skew) {
    skews
        .computeIfAbsent(
            new TenantBalanceKey(tenantId, balanceId),
            k -> {
              AtomicReference<Double> holder = new AtomicReference<>(0.0);
              Gauge.builder(LedgerMetrics.checked(SKEW), holder, AtomicReference::get)
                  .description("Shard skew of a hot balance: (max - min) / mean of shard funds")
                  .tags(LedgerMetrics.withTenant("balance_id", balanceId))
                  .register(registry);
              return holder;
            })
        .set(skew.doubleValue());
  }
}
