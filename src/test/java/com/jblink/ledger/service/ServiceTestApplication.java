package com.jblink.ledger.service;

import com.jblink.ledger.service.impl.RecordingLedgerEventSink;
import com.jblink.ledger.testsupport.SliceTestApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.context.annotation.Import;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;

/**
 * Boot anchor for the service integration tests: scans common, persistence and service only, with
 * the in-process stand-ins for the Redis-backed ports (no queue, security or web beans).
 *
 * <p>The stand-ins are {@code @TestComponent}s and {@link SliceTestApplication} keeps this class
 * out of every other component scan, so the full {@code LedgerApplication} context never picks them
 * up.
 */
@SliceTestApplication
@SpringBootApplication(
    scanBasePackages = {
      "com.jblink.ledger.common",
      "com.jblink.ledger.persistence",
      "com.jblink.ledger.service"
    })
@EntityScan("com.jblink.ledger.persistence")
@EnableJpaRepositories("com.jblink.ledger.persistence")
@Import({
  InProcessAtomicBatchMarks.class,
  InProcessBalanceLocker.class,
  InProcessBalanceMonitorCache.class,
  InProcessInflightActionQueue.class,
  InProcessInflightTimerScheduler.class,
  RecordingLedgerEventSink.class
})
public class ServiceTestApplication {}
