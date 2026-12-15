package com.jblink.ledger.service.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/** Bulk transactions (ticket 23) and bulk inflight actions (ticket 24). */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({BulkProperties.class, BulkInflightProperties.class})
public class BulkConfiguration {}
