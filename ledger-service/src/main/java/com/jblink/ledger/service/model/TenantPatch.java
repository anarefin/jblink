package com.jblink.ledger.service.model;

import java.util.Map;
import org.jspecify.annotations.Nullable;

/** A partial tenant update (07 §1). {@code null} leaves a field unchanged. */
public record TenantPatch(@Nullable TenantStatus status, @Nullable Map<String, Object> settings) {

  @Override
  public String toString() {
    return "TenantPatch[status=" + status + "]";
  }
}
