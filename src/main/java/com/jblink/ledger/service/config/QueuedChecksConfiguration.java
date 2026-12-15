package com.jblink.ledger.service.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/** Registers {@link QueuedChecksProperties} (03 §6, ticket 16). */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(QueuedChecksProperties.class)
public class QueuedChecksConfiguration {}
