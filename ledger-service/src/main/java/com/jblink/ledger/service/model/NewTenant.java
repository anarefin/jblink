package com.jblink.ledger.service.model;

import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * A tenant to create (07 §1).
 *
 * @param masterKey the master-key secret to use; generated when {@code null}
 */
public record NewTenant(String name, @Nullable String masterKey, Map<String, Object> settings) {

  public static NewTenant named(String name, @Nullable String masterKey) {
    return new NewTenant(name, masterKey, Map.of());
  }

  @Override
  public String toString() {
    return "NewTenant[name=" + name + "]";
  }
}
