package com.jblink.ledger.service.impl;

import com.jblink.ledger.persistence.repository.LedgerEventPartitionRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Keeps {@code ledger_events} partitioned ahead of time (jledger 10, D-110.1): at start-up and
 * daily (where scheduling is on, as on the worker), it creates the monthly partitions from this
 * month through {@code ledger.events.partition-months-ahead} (default 3) months ahead. The call is
 * idempotent, so every node may run it. Should it ever lapse, rows land in the default partition
 * and no write fails.
 */
@Component
class LedgerEventPartitions {

  private static final Logger log = LoggerFactory.getLogger(LedgerEventPartitions.class);

  private final LedgerEventPartitionRepository events;
  private final TransactionTemplate tx;
  private final int monthsAhead;

  LedgerEventPartitions(
      LedgerEventPartitionRepository events,
      TransactionTemplate tx,
      @Value("${ledger.events.partition-months-ahead:3}") int monthsAhead) {
    this.events = events;
    this.tx = tx;
    this.monthsAhead = monthsAhead;
  }

  @EventListener(ApplicationReadyEvent.class)
  @Scheduled(cron = "${ledger.events.partition-cron:0 20 0 * * *}", zone = "UTC")
  public void ensure() {
    try {
      Integer created = tx.execute(status -> events.ensurePartitions(monthsAhead));
      if (created != null && created > 0) {
        log.info("created {} ledger_events partition(s)", created);
      }
    } catch (RuntimeException e) {
      log.warn("ledger_events partition maintenance failed: {}", e.toString());
    }
  }
}
