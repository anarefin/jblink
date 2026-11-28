package com.jblink.ledger.queue.config;

import com.jblink.ledger.queue.producer.LineageDispatcher;
import com.jblink.ledger.service.LineageProcessor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Fund lineage (ticket 37; 08 §6): the {@code LINEAGE} outbox dispatcher, on every instance that
 * relays the outbox.
 */
@Configuration(proxyBeanMethods = false)
public class QueueLineageConfiguration {

  @Bean
  LineageDispatcher lineageDispatcher(LineageProcessor processor) {
    return new LineageDispatcher(processor);
  }
}
