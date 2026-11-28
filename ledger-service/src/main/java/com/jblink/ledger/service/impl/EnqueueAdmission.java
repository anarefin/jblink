package com.jblink.ledger.service.impl;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.ServiceUnavailableException;
import com.jblink.ledger.service.QueueBackpressure;
import com.jblink.ledger.service.config.TenantQuotaProperties;
import com.jblink.ledger.service.metrics.LedgerMetrics;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Metrics;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * Admission of a queued transaction (03 §3 step 6; 04 §7; 07 §3), checked before anything is
 * persisted, so a refused request writes no QUEUED row:
 *
 * <ol>
 *   <li>the queue-wide {@link QueueBackpressure} (Redis memory, queue depth), when a queue module
 *       provides it;
 *   <li>the tenant quota {@code ledger.tenancy.max-pending-per-tenant}: a tenant whose QUEUED rows
 *       without a child reach it is refused, other tenants are unaffected.
 * </ol>
 *
 * Both refuse with 503 {@code QUEUE_BACKPRESSURE}; the quota refusal is counted in {@code
 * ledger.queue.backpressure.rejected.total{queue,reason=tenant_quota}}.
 */
@Component
public class EnqueueAdmission {

  static final String TENANT_MESSAGE = "queue backpressure: tenant pending task limit reached";

  private final @Nullable QueueBackpressure backpressure;
  private final QueueRecoveryStore store;
  private final int maxPendingPerTenant;
  private final MeterRegistry meters;

  public EnqueueAdmission(
      ObjectProvider<QueueBackpressure> backpressure,
      QueueRecoveryStore store,
      TenantQuotaProperties quota,
      ObjectProvider<MeterRegistry> meters) {
    this.backpressure = backpressure.getIfAvailable();
    this.store = store;
    this.maxPendingPerTenant = quota.maxPendingPerTenant();
    this.meters = meters.getIfAvailable(() -> Metrics.globalRegistry);
  }

  /**
   * Returns when the bound tenant may queue another transaction.
   *
   * @throws ServiceUnavailableException {@code QUEUE_BACKPRESSURE}
   */
  public void check() {
    if (backpressure != null) {
      backpressure.assertEnqueueAllowed();
    }
    if (maxPendingPerTenant > 0 && store.pendingReaches(maxPendingPerTenant)) {
      LedgerMetrics.counter(
              meters,
              QueueBackpressure.REJECTED_METRIC,
              "queue",
              QueueBackpressure.QUEUE_TAG,
              "reason",
              "tenant_quota")
          .increment();
      throw new ServiceUnavailableException(ErrorCode.QUEUE_BACKPRESSURE, TENANT_MESSAGE);
    }
  }
}
