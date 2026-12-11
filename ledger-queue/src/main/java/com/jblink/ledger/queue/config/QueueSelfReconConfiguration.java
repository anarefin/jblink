package com.jblink.ledger.queue.config;

import com.jblink.ledger.queue.scheduler.SelfReconJob;
import com.jblink.ledger.service.SelfReconciliationService;
import com.jblink.ledger.service.TenantService;
import java.time.Clock;
import net.javacrumbs.shedlock.core.DefaultLockingTaskExecutor;
import net.javacrumbs.shedlock.core.LockProvider;
import net.javacrumbs.shedlock.core.LockingTaskExecutor;
import net.javacrumbs.shedlock.provider.redis.spring.RedisLockProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Jledger 12 (D-112.1): the self-reconciliation job, ticking on worker instances while {@code
 * ledger.self-recon.enabled=true} (the default), guarded per tenant and fire by ticket 31's
 * ShedLock Redis provider (locks {@code ledger:lock:shedlock:self-recon:<tenant>:<fire>}). The
 * provider beans are declared here as well, {@code @ConditionalOnMissingBean} with the same
 * settings as {@link QueueSnapshotConfiguration}, so the job still has them when the snapshot job
 * is switched off.
 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@EnableConfigurationProperties(SelfReconProperties.class)
@ConditionalOnExpression(QueueSelfReconConfiguration.WORKER_AND_SELF_RECON)
public class QueueSelfReconConfiguration {

  static final String WORKER_AND_SELF_RECON =
      "${ledger.queue.worker.enabled:false} and ${ledger.self-recon.enabled:true}";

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
  SelfReconJob selfReconJob(
      LockingTaskExecutor locks,
      TenantService tenants,
      SelfReconciliationService selfRecon,
      SelfReconProperties properties,
      Clock clock) {
    return new SelfReconJob(
        locks,
        tenants,
        selfRecon,
        properties.cron(),
        properties.lockAtMostFor(),
        properties.lockAtLeastFor(),
        clock,
        clock.instant());
  }
}
