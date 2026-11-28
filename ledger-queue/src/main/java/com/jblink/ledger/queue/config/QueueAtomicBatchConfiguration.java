package com.jblink.ledger.queue.config;

import com.jblink.ledger.queue.lock.RedisAtomicBatchMarks;
import com.jblink.ledger.service.config.BulkProperties;
import org.redisson.api.RedissonClient;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** The atomic bulk batch marks (ticket 23; 03 §11 BK-4) on the application's Redisson client. */
@Configuration(proxyBeanMethods = false)
public class QueueAtomicBatchConfiguration {

  @Bean
  RedisAtomicBatchMarks atomicBatchMarks(RedissonClient redisson, BulkProperties bulk) {
    return new RedisAtomicBatchMarks(redisson, bulk.markTtl());
  }
}
