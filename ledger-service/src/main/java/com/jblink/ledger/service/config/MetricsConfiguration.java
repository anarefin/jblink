package com.jblink.ledger.service.config;

import com.jblink.ledger.service.metrics.TenantTagMeterFilter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** The {@code ledger.*} metric conventions (09 §2); Boot applies the filter to every registry. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(MetricsConfiguration.MetricsProperties.class)
public class MetricsConfiguration {

  @Bean
  TenantTagMeterFilter ledgerTenantTagMeterFilter(MetricsProperties properties) {
    return new TenantTagMeterFilter(properties.tenantTagEnabled());
  }

  /**
   * {@code ledger.metrics.*}.
   *
   * @param tenantTagEnabled keep the {@code tenant} tag on {@code ledger.*} meters (default false)
   */
  @ConfigurationProperties("ledger.metrics")
  public record MetricsProperties(@DefaultValue("false") boolean tenantTagEnabled) {}
}
