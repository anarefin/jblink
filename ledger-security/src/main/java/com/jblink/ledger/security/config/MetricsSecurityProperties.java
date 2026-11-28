package com.jblink.ledger.security.config;

import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * {@code ledger.security.metrics-bearer-token} ({@code JBLINK_METRICS_BEARER_TOKEN}, 07 §7, 09
 * §1.1): the bearer token a Prometheus scrape of {@code /metrics} must present. With none in secure
 * mode the scrape answers 403 {@code AUTH_METRICS_DISABLED}.
 */
@ConfigurationProperties("ledger.security")
public record MetricsSecurityProperties(@Nullable String metricsBearerToken) {

  @Override
  public String toString() {
    return "MetricsSecurityProperties[metricsBearerToken="
        + (metricsBearerToken == null ? "unset" : "[REDACTED]")
        + "]";
  }
}
