package com.jblink.ledger.queue.config;

import com.jblink.ledger.common.util.IdGenerator;
import com.jblink.ledger.queue.producer.RedisQueueBackpressure;
import com.jblink.ledger.queue.scheduler.InflightTimerSweepSource;
import com.jblink.ledger.queue.scheduler.LeaderElectedJob;
import com.jblink.ledger.queue.scheduler.OverdueSweeper;
import com.jblink.ledger.queue.scheduler.RedisRecoveryRunLog;
import com.jblink.ledger.queue.scheduler.ScheduledTransactionSweepSource;
import com.jblink.ledger.queue.scheduler.SweepSource;
import com.jblink.ledger.service.InflightTimerRecovery;
import com.jblink.ledger.service.InflightTimerScheduler;
import com.jblink.ledger.service.OverdueScheduledTransactions;
import com.jblink.ledger.service.QueueBackpressure;
import com.jblink.ledger.service.QueuedTransactionRecovery;
import com.jblink.ledger.service.RecoveryRunLog;
import com.jblink.ledger.service.TenantService;
import com.jblink.ledger.service.config.RecoveryProperties;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Metrics;
import java.time.Clock;
import java.util.List;
import org.redisson.api.RedissonClient;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Ticket 17 (04 §5, §6, §7): backpressure on every instance that accepts queued transactions, the
 * last-run log of recovery, and, with the partition worker ({@code worker} profile) and {@code
 * ledger.recovery.enabled}, the leader-elected recovery job ({@code ledger:lock:job:recovery}) and
 * sweeper ({@code ledger:lock:job:sweeper}).
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(BackpressureProperties.class)
public class QueueRecoveryConfiguration {

  static final String WORKER_AND_RECOVERY =
      "${ledger.queue.worker.enabled:false} and ${ledger.recovery.enabled:true}";

  @Bean
  QueueBackpressure queueBackpressure(
      RedissonClient redisson,
      QueueProperties queue,
      BackpressureProperties properties,
      ObjectProvider<MeterRegistry> meters) {
    return RedisQueueBackpressure.of(
        redisson,
        queue.numberOfQueues(),
        properties,
        meters.getIfAvailable(() -> Metrics.globalRegistry));
  }

  @Bean
  RecoveryRunLog recoveryRunLog(RedissonClient redisson) {
    return new RedisRecoveryRunLog(redisson);
  }

  @Bean
  SweepSource scheduledTransactionSweepSource(
      RedissonClient redisson,
      OverdueScheduledTransactions scheduled,
      IdGenerator ids,
      QueueProperties queue,
      RecoveryProperties recovery) {
    return new ScheduledTransactionSweepSource(
        redisson,
        scheduled,
        ids,
        queue.numberOfQueues(),
        recovery.scheduledGrace(),
        recovery.sweepBatchSize());
  }

  /** Ticket 21's timers, rebuilt from the inflight date columns when Redis lost them. */
  @Bean
  SweepSource inflightTimerSweepSource(
      InflightTimerRecovery timers,
      ObjectProvider<InflightTimerScheduler> scheduler,
      RecoveryProperties recovery) {
    return new InflightTimerSweepSource(
        timers, scheduler, recovery.scheduledGrace(), recovery.sweepBatchSize());
  }

  @Bean
  OverdueSweeper overdueSweeper(
      RedissonClient redisson,
      TenantService tenants,
      List<SweepSource> sources,
      RecoveryProperties recovery,
      Clock clock,
      ObjectProvider<MeterRegistry> meters) {
    return new OverdueSweeper(
        redisson,
        tenants,
        sources,
        recovery.reenqueueCooldown(),
        clock,
        meters.getIfAvailable(() -> Metrics.globalRegistry));
  }

  @Bean
  @ConditionalOnExpression(WORKER_AND_RECOVERY)
  LeaderElectedJob recoveryJob(
      RedissonClient redisson, QueuedTransactionRecovery recovery, RecoveryProperties properties) {
    return new LeaderElectedJob(
        redisson, "recovery", properties.interval(), recovery::recoverAllTenants);
  }

  @Bean
  @ConditionalOnExpression(WORKER_AND_RECOVERY)
  LeaderElectedJob sweeperJob(
      RedissonClient redisson, OverdueSweeper sweeper, RecoveryProperties properties) {
    return new LeaderElectedJob(redisson, "sweeper", properties.sweepInterval(), sweeper::sweep);
  }
}
