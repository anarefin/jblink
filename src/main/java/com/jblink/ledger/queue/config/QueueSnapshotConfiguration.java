package com.jblink.ledger.queue.config;

import com.jblink.ledger.common.time.BusinessTimezone;
import com.jblink.ledger.queue.scheduler.BalanceSnapshotJob;
import com.jblink.ledger.queue.scheduler.ExportRecoveryJob;
import com.jblink.ledger.service.EodService;
import com.jblink.ledger.service.ExportService;
import com.jblink.ledger.service.schedule.EodSchedule;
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
 * Ticket 31 (03 §12, 09 §5), jledger 17: the EOD job, {@code @Scheduled} on the worker profile and
 * ShedLock-guarded through ShedLock's Redis provider (the {@code shedlock-spring} and {@code
 * shedlock-provider-redis-spring} dependencies of this module) on the Redisson-backed {@link
 * RedisConnectionFactory}. Lock keys are {@value #KEY_PREFIX}{@code :}{@value #ENVIRONMENT}{@code
 * :<name>} (ruling 9: global keys start with {@code ledger:}).
 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@EnableConfigurationProperties(SnapshotJobProperties.class)
@ConditionalOnExpression(QueueSnapshotConfiguration.WORKER_AND_SNAPSHOTS)
public class QueueSnapshotConfiguration {

  static final String WORKER_AND_SNAPSHOTS =
      "${ledger.queue.worker.enabled:false} and ${ledger.snapshots.enabled:true}";

  static final String KEY_PREFIX = "ledger:lock";
  static final String ENVIRONMENT = "shedlock";

  /** The ShedLock provider; another scheduled job reuses it by injecting {@link LockProvider}. */
  @Bean
  @ConditionalOnMissingBean
  LockProvider shedLockProvider(RedisConnectionFactory connections) {
    return new RedisLockProvider.Builder(connections)
        .keyPrefix(KEY_PREFIX)
        .environment(ENVIRONMENT)
        .build();
  }

  @Bean
  @ConditionalOnMissingBean
  LockingTaskExecutor shedLockTaskExecutor(LockProvider locks) {
    return new DefaultLockingTaskExecutor(locks);
  }

  @Bean
  BalanceSnapshotJob balanceSnapshotJob(
      LockingTaskExecutor locks,
      EodService eod,
      BusinessTimezone timezone,
      SnapshotJobProperties properties,
      Clock clock,
      ObjectProvider<MeterRegistry> meters) {
    return new BalanceSnapshotJob(
        locks,
        eod,
        timezone,
        // When the ledger opened: the general ledger's creation, seeded by the baseline migration.
        () -> eod.openedAt().orElseGet(clock::instant),
        EodSchedule.of(properties.cron()),
        properties.batchSize(),
        properties.lockAtMostFor(),
        properties.lockAtLeastFor(),
        clock,
        properties.maxCatchUpDays(),
        meters.getIfAvailable(() -> Metrics.globalRegistry));
  }

  /** Marks exports left unfinished by a dead node as failed (ledger.export.stale-after). */
  @Bean
  ExportRecoveryJob exportRecoveryJob(ExportService exports) {
    return new ExportRecoveryJob(exports);
  }
}
