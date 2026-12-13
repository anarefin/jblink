package com.jblink.ledger.queue.config;

import com.jblink.ledger.queue.scheduler.LeaderElectedJob;
import com.jblink.ledger.service.LedgerEventSequencer;
import com.jblink.ledger.service.config.EventSequencerProperties;
import org.redisson.api.RedissonClient;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * ADR 0006: the event sequencer, a {@link LeaderElectedJob} ({@code
 * ledger:lock:job:event-sequencer}) on worker instances while {@code
 * ledger.events.sequencer.enabled}. Every {@code interval} one instance gives the committed events
 * in {@code ledger_event_inbox} their seqs. A feed read runs the same sequencer too, so readers
 * never wait for the job.
 */
@Configuration(proxyBeanMethods = false)
public class EventSequencerJobConfiguration {

  public static final String JOB_NAME = "event-sequencer";

  static final String WORKER_AND_SEQUENCER =
      "${ledger.queue.worker.enabled:false} and ${ledger.events.sequencer.enabled:true}";

  @Bean
  @ConditionalOnExpression(WORKER_AND_SEQUENCER)
  LeaderElectedJob eventSequencerJob(
      RedissonClient redisson,
      LedgerEventSequencer sequencer,
      EventSequencerProperties properties) {
    return new LeaderElectedJob(redisson, JOB_NAME, properties.interval(), sequencer::drain);
  }
}
