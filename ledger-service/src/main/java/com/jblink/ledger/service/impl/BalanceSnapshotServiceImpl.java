package com.jblink.ledger.service.impl;

import com.jblink.ledger.common.exception.ValidationException;
import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.service.BalanceSnapshotService;
import com.jblink.ledger.service.metrics.LedgerMetrics;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Metrics;
import java.time.Clock;
import java.time.Instant;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

/**
 * Snapshots of the bound tenant's balances, batch by batch in {@code balances.id} order (Jblink
 * {@code take_daily_balance_snapshots_batched}). Every batch is stamped with the same {@code now},
 * so a run that crosses midnight still writes one UTC day. Written snapshots are counted in {@value
 * #METRIC}; logs carry only counts and the tenant id.
 */
@Service
public class BalanceSnapshotServiceImpl implements BalanceSnapshotService, DisposableBean {

  public static final String METRIC = "ledger.balance.snapshots.written.total";

  private static final Logger log = LoggerFactory.getLogger(BalanceSnapshotServiceImpl.class);

  private final BalanceSnapshotWriter writer;
  private final Clock clock;
  private final MeterRegistry meters;
  private final ExecutorService async = Executors.newVirtualThreadPerTaskExecutor();

  public BalanceSnapshotServiceImpl(
      BalanceSnapshotWriter writer, Clock clock, ObjectProvider<MeterRegistry> meters) {
    this.writer = writer;
    this.clock = clock;
    this.meters = meters.getIfAvailable(() -> Metrics.globalRegistry);
  }

  @Override
  public int takeSnapshots(int batchSize) {
    if (batchSize < 1) {
      throw new ValidationException("batch_size must be a positive integer");
    }
    String tenant = TenantContext.require();
    Instant now = clock.instant();
    int written = 0;
    long after = 0;
    while (true) {
      BalanceSnapshotWriter.Outcome batch = writer.batch(after, batchSize, now);
      written += batch.written();
      after = batch.lastId();
      if (batch.balances() < batchSize) {
        break;
      }
    }
    LedgerMetrics.counter(meters, METRIC).increment(written);
    log.info("tenant {}: {} balance snapshots written", tenant, written);
    return written;
  }

  @Override
  public void startSnapshots(int batchSize) {
    if (batchSize < 1) {
      throw new ValidationException("batch_size must be a positive integer");
    }
    String tenant = TenantContext.require();
    async.execute(() -> {
      try {
        TenantContext.callAs(tenant, () -> takeSnapshots(batchSize));
      } catch (RuntimeException e) {
        log.warn("tenant {}: balance snapshots failed: {}", tenant, e.toString());
      }
    });
  }

  /** Stops taking runs and gives running ones a moment to finish. */
  @Override
  public void destroy() throws InterruptedException {
    async.shutdown();
    if (!async.awaitTermination(10, TimeUnit.SECONDS)) {
      log.warn("balance snapshots still running at shutdown");
      async.shutdownNow();
    }
  }
}
