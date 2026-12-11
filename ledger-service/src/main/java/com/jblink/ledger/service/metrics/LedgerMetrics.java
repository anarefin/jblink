package com.jblink.ledger.service.metrics;

import com.jblink.ledger.common.tenant.TenantContext;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tags;
import io.micrometer.core.instrument.Timer;

/**
 * The metric naming and tagging convention (09 §2) every ticket follows when it adds an instrument
 * from the 09 §2 table:
 *
 * <ul>
 *   <li>names start with {@code ledger.} (dot-separated; Prometheus shows {@code ledger_…});
 *   <li>the bound tenant, if any, goes in a {@code tenant} tag. {@link TenantTagMeterFilter} drops
 *       that tag from every {@code ledger.*} meter unless {@code
 *       ledger.metrics.tenant-tag-enabled=true}, so tenant cardinality is opt-in;
 *   <li>tag values are identifiers or small enums, never PII, amounts, references or secrets.
 * </ul>
 */
public final class LedgerMetrics {

  public static final String PREFIX = "ledger.";
  public static final String TENANT_TAG = "tenant";

  /** Counter: balances found drifting by the self-reconciliation (jledger 12), per tenant. */
  public static final String SELF_RECON_DRIFT = "ledger.self_recon.drift";

  /** Counter: business dates the EOD catch-up left unclosed (jledger 17), per tenant. */
  public static final String EOD_SKIPPED_DATES = "ledger.eod.skipped_dates";

  /**
   * Meters that keep the {@code tenant} tag even without {@code ledger.metrics.tenant-tag-enabled}:
   * their alert must name the tenant (ticket 12: "per tenant, no PII"), and they move rarely, so
   * the extra series are few.
   */
  public static final java.util.Set<String> ALWAYS_PER_TENANT =
      java.util.Set.of(SELF_RECON_DRIFT, EOD_SKIPPED_DATES);

  private LedgerMetrics() {}

  /** A counter {@code name} with {@code tags} (key/value pairs) plus the tenant tag. */
  public static Counter counter(MeterRegistry registry, String name, String... tags) {
    return registry.counter(checked(name), withTenant(tags));
  }

  /** A timer {@code name} with {@code tags} (key/value pairs) plus the tenant tag. */
  public static Timer timer(MeterRegistry registry, String name, String... tags) {
    return registry.timer(checked(name), withTenant(tags));
  }

  /** {@code tags} (key/value pairs) plus {@code tenant=<bound tenant>} when one is bound. */
  public static Tags withTenant(String... tags) {
    Tags result = Tags.of(tags);
    return TenantContext.current().map(t -> result.and(TENANT_TAG, t)).orElse(result);
  }

  static String checked(String name) {
    if (!name.startsWith(PREFIX) || name.length() == PREFIX.length()) {
      throw new IllegalArgumentException("ledger metric names start with 'ledger.': " + name);
    }
    return name;
  }
}
