package com.jblink.ledger.queue.config;

import com.jblink.ledger.queue.scheduler.HashChainJob;
import com.jblink.ledger.service.ChainVerificationService;
import com.jblink.ledger.service.HashChainService;
import com.jblink.ledger.service.TenantService;
import com.jblink.ledger.service.config.MetricsConfiguration.MetricsProperties;
import com.jblink.ledger.service.metrics.ChainMetrics;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Metrics;
import java.time.Clock;
import net.javacrumbs.shedlock.core.DefaultLockingTaskExecutor;
import net.javacrumbs.shedlock.core.LockProvider;
import net.javacrumbs.shedlock.core.LockingTaskExecutor;
import net.javacrumbs.shedlock.provider.redis.spring.RedisLockProvider;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Ticket 32 (03 §13, 09 §1.1): the hash chain sealer, {@code @Scheduled} every {@code
 * ledger.transaction.hashchain.poll-interval} on worker instances while {@code
 * ledger.transaction.hashchain.enabled=true}, and guarded by ticket 31's ShedLock Redis provider
 * (lock {@code ledger:lock:shedlock:hashchain}). The provider beans are declared here as well,
 * {@code @ConditionalOnMissingBean} with the same settings as {@link QueueSnapshotConfiguration},
 * so the sealer still has them when the snapshot job is switched off.
 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@EnableConfigurationProperties(HashChainProperties.class)
@ConditionalOnExpression(QueueHashChainConfiguration.WORKER_AND_HASHCHAIN)
public class QueueHashChainConfiguration {

  static final String WORKER_AND_HASHCHAIN =
      "${ledger.queue.worker.enabled:false} and ${ledger.transaction.hashchain.enabled:false}";

  @Bean
  @ConditionalOnMissingBean
  LockProvider shedLockProvider(RedisConnectionFactory connections) {
    return new RedisLockProvider.Builder(connections)
        .keyPrefix(QueueSnapshotConfiguration.KEY_PREFIX)
        .environment(QueueSnapshotConfiguration.ENVIRONMENT)
        .build();
  }

  @Bean
  @ConditionalOnMissingBean
  LockingTaskExecutor shedLockTaskExecutor(LockProvider locks) {
    return new DefaultLockingTaskExecutor(locks);
  }

  @Bean
  ChainMetrics chainMetrics(
      ObjectProvider<MeterRegistry> meters, MetricsProperties metrics, Clock clock) {
    return new ChainMetrics(
        meters.getIfAvailable(() -> Metrics.globalRegistry), metrics.tenantTagEnabled(), clock);
  }

  @Bean
  HashChainJob hashChainJob(
      LockingTaskExecutor locks,
      TenantService tenants,
      HashChainService chain,
      ChainMetrics metrics,
      HashChainProperties properties,
      ChainVerificationService verification,
      Clock clock) {
    return new HashChainJob(
        locks,
        tenants,
        chain,
        metrics,
        properties.batchSize(),
        HashChainProperties.MAX_BATCHES_PER_TICK,
        properties.trailingDelay(),
        properties.lockAtMostFor(),
        verification,
        properties.verifyInterval(),
        clock);
  }
}
