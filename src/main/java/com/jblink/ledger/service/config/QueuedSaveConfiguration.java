package com.jblink.ledger.service.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/** Registers {@link QueuedSaveProperties} (04 §9). */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(QueuedSaveProperties.class)
public class QueuedSaveConfiguration {}
