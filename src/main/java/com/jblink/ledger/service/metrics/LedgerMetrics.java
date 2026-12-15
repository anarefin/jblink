package com.jblink.ledger.service.metrics;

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
 *   <li>tag values are identifiers or small enums, never PII, amounts, references or secrets.
 * </ul>
 */
public final class LedgerMetrics {

  public static final String PREFIX = "ledger.";

  /** Counter: balances found drifting by the self-reconciliation (jledger 12). */
  public static final String SELF_RECON_DRIFT = "ledger.self_recon.drift";

  /** Counter: business dates the EOD catch-up left unclosed (jledger 17). */
  public static final String EOD_SKIPPED_DATES = "ledger.eod.skipped_dates";

  private LedgerMetrics() {}

  /** A counter {@code name} with {@code tags} (key/value pairs). */
  public static Counter counter(MeterRegistry registry, String name, String... tags) {
    return registry.counter(checked(name), Tags.of(tags));
  }

  /** A timer {@code name} with {@code tags} (key/value pairs). */
  public static Timer timer(MeterRegistry registry, String name, String... tags) {
    return registry.timer(checked(name), Tags.of(tags));
  }

  static String checked(String name) {
    if (!name.startsWith(PREFIX) || name.length() == PREFIX.length()) {
      throw new IllegalArgumentException("ledger metric names start with 'ledger.': " + name);
    }
    return name;
  }
}
