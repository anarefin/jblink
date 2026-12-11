package com.jblink.ledger.service.model;

import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * A partial tenant update (07 §1). {@code null} leaves a field unchanged.
 *
 * @param timezone a new IANA zone ID (jledger 09)
 */
public record TenantPatch(
    @Nullable TenantStatus status,
    @Nullable Map<String, Object> settings,
    @Nullable String timezone) {

  public TenantPatch(@Nullable TenantStatus status, @Nullable Map<String, Object> settings) {
    this(status, settings, null);
  }

  @Override
  public String toString() {
    return "TenantPatch[status=" + status + ", timezone=" + timezone + "]";
  }
}
