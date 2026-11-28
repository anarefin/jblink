package com.jblink.ledger.service.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/** Registers {@link CoalescingProperties} (ticket 19, 04 §3.5). */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(CoalescingProperties.class)
public class CoalescingConfiguration {}
