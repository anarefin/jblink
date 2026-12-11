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
 * @param authMode {@code JBLINK_AUTH_MODE}: {@code credentials} (default) verifies master keys, API
 *     keys and JWTs in the ledger; {@code gateway} (jledger 19, D-119.1) verifies none and trusts
 *     the tenant and caller headers of the gateway in front of it ({@code
 *     GatewayAuthenticationFilter})
 * @param gatewaySharedSecret {@code JBLINK_GATEWAY_SHARED_SECRET}: in gateway mode, when set, every
 *     non-public request must carry it as {@code X-Jblink-Gateway-Secret}
 */
@ConfigurationProperties("ledger.security")
public record LedgerSecurityProperties(
    @DefaultValue("true") boolean secure,
    @Nullable String platformAdminKey,
    @DefaultValue("credentials") AuthMode authMode,
    @Nullable String gatewaySharedSecret) {

  /** Who authenticates callers: the ledger itself, or the gateway in front of it. */
  public enum AuthMode {
    CREDENTIALS,
    GATEWAY
  }

  @Override
  public String toString() {
    return "LedgerSecurityProperties[secure=" + secure + ", authMode=" + authMode + "]";
  }
}
