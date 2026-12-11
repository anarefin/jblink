package com.jblink.ledger.service.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/**
 * Registers {@link RecoveryProperties} and {@link TenantQuotaProperties} (ticket 17), and {@link
 * HotBalanceRebalanceProperties} (jledger 15).
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({
  RecoveryProperties.class,
  TenantQuotaProperties.class,
  HotBalanceRebalanceProperties.class
})
public class RecoveryConfiguration {}
