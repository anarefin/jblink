package com.jblink.ledger.service.metrics;

import com.jblink.ledger.service.model.ChainReport;
import com.jblink.ledger.service.model.ChainStatus;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.ToDoubleFunction;

/**
 * The hash chain gauges (09 §2, 03 §13): {@value #BACKLOG} (unsealed rows past the trailing delay),
 * {@value #HEAD_SEQ} (sealed rows, {@code chain_state.last_seq}) and {@value #LAG_SECONDS} (how
 * long a chain with a backlog has not advanced; 0 when caught up). With {@code
 * ledger.metrics.tenant-tag-enabled} each tenant gets its own series tagged {@code tenant}; without
 * it one series each aggregates every tenant (backlog and head summed, lag the worst), since
 * per-tenant gauges with the tag dropped would collapse into one arbitrary tenant's value.
 *
 * <p>{@value #VERIFY_STATUS} (jledger 07, D-107) is the last scheduled chain verification: 1 when
 * the tenant's chain matched, 0 on a mismatch. Untagged, it is the worst tenant's (0 if any chain
 * is broken, 1 when none has been verified yet).
 */
public final class ChainMetrics {

  public static final String BACKLOG = "ledger.chain.backlog";
  public static final String HEAD_SEQ = "ledger.chain.head_seq";
  public static final String LAG_SECONDS = "ledger.chain.lag_seconds";
  public static final String VERIFY_STATUS = "ledger.chain.verify_status";

  private record Values(long backlog, long headSeq, double lagSeconds) {}

  private final MeterRegistry registry;
  private final boolean tenantTagged;
  private final Clock clock;
  private final Map<String, Values> tenants = new ConcurrentHashMap<>();
  private final Map<String, Double> verified = new ConcurrentHashMap<>();

  public ChainMetrics(MeterRegistry registry, boolean tenantTagged, Clock clock) {
    this.registry = registry;
    this.tenantTagged = tenantTagged;
    this.clock = clock;
    if (!tenantTagged) {
      gauge(BACKLOG, null, m -> sum(Values::backlog));
      gauge(HEAD_SEQ, null, m -> sum(Values::headSeq));
      gauge(
          LAG_SECONDS,
          null,
          m -> m.values().stream().mapToDouble(Values::lagSeconds).max().orElse(0));
      Gauge.builder(
              VERIFY_STATUS,
              verified,
              m -> m.values().stream().mapToDouble(Double::doubleValue).min().orElse(1))
          .register(registry);
    }
  }

  /** Records a tenant's scheduled chain verification: 1 when it matched, 0 on a mismatch. */
  public void recordVerification(ChainReport report) {
    String tenant = report.tenantId();
    Double previous = verified.put(tenant, report.verified() ? 1d : 0d);
    if (tenantTagged && previous == null) {
      Gauge.builder(VERIFY_STATUS, verified, m -> m.getOrDefault(tenant, 1d))
          .tag(LedgerMetrics.TENANT_TAG, tenant)
          .register(registry);
    }
  }

  /** Records a tenant's chain after a sealing tick. */
  public void record(ChainStatus status) {
    double lag =
        status.backlog() == 0
            ? 0
            : Math.max(0, Duration.between(status.updatedAt(), clock.instant()).toMillis() / 1000d);
    Values previous =
        tenants.put(status.tenantId(), new Values(status.backlog(), status.headSeq(), lag));
    if (tenantTagged && previous == null) {
      String tenant = status.tenantId();
      gauge(BACKLOG, tenant, m -> value(m, tenant, Values::backlog));
      gauge(HEAD_SEQ, tenant, m -> value(m, tenant, Values::headSeq));
      gauge(LAG_SECONDS, tenant, m -> value(m, tenant, Values::lagSeconds));
    }
  }

  private void gauge(
      String name,
      @org.jspecify.annotations.Nullable String tenant,
      ToDoubleFunction<Map<String, Values>> f) {
    Gauge.Builder<Map<String, Values>> builder = Gauge.builder(name, tenants, f);
    if (tenant != null) {
      builder.tag(LedgerMetrics.TENANT_TAG, tenant);
    }
    builder.register(registry);
  }

  private double sum(ToDoubleFunction<Values> f) {
    return tenants.values().stream().mapToDouble(f).sum();
  }

  private static double value(Map<String, Values> m, String tenant, ToDoubleFunction<Values> f) {
    Values v = m.get(tenant);
    return v == null ? 0 : f.applyAsDouble(v);
  }
}
