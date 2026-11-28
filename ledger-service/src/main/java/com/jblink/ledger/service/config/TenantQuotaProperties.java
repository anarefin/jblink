package com.jblink.ledger.service.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code ledger.tenancy.max-pending-per-tenant} (07 §3, 09 §1.1), bound apart from {@link
 * TenancyProperties} under the same prefix.
 *
 * @param maxPendingPerTenant a tenant whose QUEUED rows without a child reach this number gets 503
 *     {@code QUEUE_BACKPRESSURE} for further queued requests; 0 turns the quota off
 */
@ConfigurationProperties("ledger.tenancy")
public record TenantQuotaProperties(@DefaultValue("0") int maxPendingPerTenant) {

  public TenantQuotaProperties {
    if (maxPendingPerTenant < 0) {
      throw new IllegalArgumentException("ledger.tenancy.max-pending-per-tenant must be >= 0");
    }
  }
}
