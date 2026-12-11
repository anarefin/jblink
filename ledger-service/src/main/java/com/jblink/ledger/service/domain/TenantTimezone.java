package com.jblink.ledger.service.domain;

import java.time.ZoneId;

/**
 * A tenant's timezone (jledger 09, Q11): an IANA zone ID such as {@code Asia/Dhaka}. The daily jobs
 * (self-reconciliation, EOD snapshots) use it for the tenant's day boundary.
 */
public final class TenantTimezone {

  /** The timezone of a tenant created without one, and of existing tenants (V109.1). */
  public static final String DEFAULT = "Asia/Dhaka";

  private TenantTimezone() {}

  /**
   * Whether {@code value} is a region ID the JDK's IANA time-zone database knows, spelled exactly
   * (case included). Offsets such as {@code +06:00} or {@code UTC+6} are not IANA zone IDs.
   */
  public static boolean isValid(String value) {
    return ZoneId.getAvailableZoneIds().contains(value);
  }
}
