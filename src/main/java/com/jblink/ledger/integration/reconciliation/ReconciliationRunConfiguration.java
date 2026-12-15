package com.jblink.ledger.integration.reconciliation;

import com.jblink.ledger.service.ReconciliationRunService;
import com.jblink.ledger.service.config.ReconciliationProperties;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Metrics;
import org.redisson.api.RedissonClient;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Reconciliation runs (ticket 36, 08 §5.4): processed only in the worker role (09 §5). */
@Configuration(proxyBeanMethods = false)
public class ReconciliationRunConfiguration {

  @Bean
  @ConditionalOnProperty(name = "ledger.queue.worker.enabled", havingValue = "true")
  ReconciliationRunner reconciliationRunner(
      ReconciliationRunService runs,
      ReconciliationProperties properties,
      RedissonClient redisson,
      ObjectProvider<MeterRegistry> meters) {
    return new ReconciliationRunner(
        runs, properties, redisson, meters.getIfAvailable(() -> Metrics.globalRegistry));
  }
}
