package com.jblink.ledger.persistence.config;

import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * The {@code ledger_admin} connection (07 §1, 02 §3) used by the platform-admin tenant API and by
 * master-key verification: the only role that can reach {@code ledger.tenants}.
 *
 * @param url JDBC URL; defaults to {@code spring.datasource.url}
 * @param username defaults to {@code ledger_admin}
 * @param password {@code LEDGER_DB_ADMIN_PASSWORD}
 * @param maximumPoolSize small: admin traffic is rare apart from master-key checks
 */
@ConfigurationProperties("ledger.datasource.admin")
public record AdminDataSourceProperties(
    @Nullable String url,
    @DefaultValue("ledger_admin") String username,
    @DefaultValue("") String password,
    @DefaultValue("5") int maximumPoolSize) {

  @Override
  public String toString() {
    return "AdminDataSourceProperties[url=" + url + ", username=" + username + "]";
  }
}
