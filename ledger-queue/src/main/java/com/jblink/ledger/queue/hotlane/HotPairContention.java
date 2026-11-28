package com.jblink.ledger.queue.hotlane;

import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.queue.consumer.LockContentionListener;
import com.jblink.ledger.service.QueuedPairService;
import com.jblink.ledger.service.metrics.LedgerMetrics;
import com.jblink.ledger.service.model.TransactionTask;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Ticket 15's lock-contention hook as the hot-pair counter (04 §3.6; Jblink {@code
 * hotpairs.RecordContention}): each lock failure of a queued task counts against its pair, and the
 * threshold marks the pair PROMOTING. Counted in {@code ledger.hotpairs.contention.total}. Never
 * throws: a lookup or Redis failure is logged and the task's retry goes on.
 */
public class HotPairContention implements LockContentionListener {

  public static final String CONTENTION_METRIC = "ledger.hotpairs.contention.total";

  private static final Logger log = LoggerFactory.getLogger(HotPairContention.class);

  private final HotPairs pairs;
  private final QueuedPairService queued;
  private final MeterRegistry meters;

  public HotPairContention(HotPairs pairs, QueuedPairService queued, MeterRegistry meters) {
    this.pairs = pairs;
    this.queued = queued;
    this.meters = meters;
  }

  @Override
  public void onLockContention(TransactionTask task) {
    try {
      TenantContext.callAs(task.tenantId(), () -> record(task));
    } catch (RuntimeException e) {
      log.warn("hot-pair contention not recorded: {}", e.getClass().getSimpleName());
    }
  }

  private boolean record(TransactionTask task) {
    Optional<QueuedPairService.Pair> pair = queued.pairOf(task.parentTransactionId());
    if (pair.isEmpty()) {
      return false;
    }
    QueuedPairService.Pair p = pair.get();
    HotPairs.Contention contention =
        pairs.recordContention(
            task.tenantId(), HotPairs.pairKey(p.source(), p.destination(), p.currency()));
    LedgerMetrics.counter(meters, CONTENTION_METRIC).increment();
    if (contention.promoting()) {
      log.info(
          "hot-pair contention threshold reached after {} lock failures; pair marked for promotion",
          contention.count());
    }
    return true;
  }
}
