package com.jblink.ledger.security.config;

import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code ledger.security.*} (07 §1, §4.1; 09 §1.1).
 *
 * @param secure {@code JBLINK_SERVER_SECURE}; {@code false} disables tenant authentication, and is
 *     honoured only under profile {@code local} (start-up fails under {@code prod})
 * @param platformAdminKey the bootstrap platform-admin key, sent as {@code X-Platform-Key}; with
 *     none configured that header never authenticates
 */
@ConfigurationProperties("ledger.security")
public record LedgerSecurityProperties(
    @DefaultValue("true") boolean secure, @Nullable String platformAdminKey) {

  @Override
  public String toString() {
    return "LedgerSecurityProperties[secure=" + secure + "]";
  }
}
