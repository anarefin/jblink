package com.jblink.ledger.service.metrics;

import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.Tag;
import io.micrometer.core.instrument.config.MeterFilter;
import java.util.ArrayList;
import java.util.List;

/**
 * Keeps the {@code tenant} tag on {@code ledger.*} meters only when {@code
 * ledger.metrics.tenant-tag-enabled=true} (09 §2): per-tenant series are opt-in because they
 * multiply cardinality by the number of tenants. The meters in {@link
 * LedgerMetrics#ALWAYS_PER_TENANT} (self-reconciliation drift, EOD gaps) keep it always. Other
 * meters are left alone.
 */
public final class TenantTagMeterFilter implements MeterFilter {

  private final boolean tenantTagEnabled;

  public TenantTagMeterFilter(boolean tenantTagEnabled) {
    this.tenantTagEnabled = tenantTagEnabled;
  }

  @Override
  public Meter.Id map(Meter.Id id) {
    if (tenantTagEnabled
        || !id.getName().startsWith(LedgerMetrics.PREFIX)
        || LedgerMetrics.ALWAYS_PER_TENANT.contains(id.getName())) {
      return id;
    }
    List<Tag> kept = new ArrayList<>();
    for (Tag tag : id.getTagsAsIterable()) {
      if (!LedgerMetrics.TENANT_TAG.equals(tag.getKey())) {
        kept.add(tag);
      }
    }
    return kept.size() == id.getTags().size() ? id : id.replaceTags(kept);
  }
}
