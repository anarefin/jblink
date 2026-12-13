package com.jblink.ledger.service.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/** Binds {@code ledger.events.sequencer.*} (ADR 0006). */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(EventSequencerProperties.class)
public class EventSequencerConfiguration {}
