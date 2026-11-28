package com.jblink.ledger.queue.monitor;

import com.jblink.ledger.service.BalanceMonitorService;
import com.jblink.ledger.service.BalanceService;
import com.jblink.ledger.service.domain.BalanceSnapshot;
import com.jblink.ledger.service.model.Balance;
import com.jblink.ledger.service.outbox.OutboxDispatcher;
import com.jblink.ledger.service.outbox.OutboxEvent;
import com.jblink.ledger.service.outbox.OutboxEventType;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/**
 * Delivers {@code MONITOR_EVAL} outbox events (08 §3, 03 §4 step 9; ticket 28): evaluates the
 * balance's monitors against the snapshot the committing write recorded. At most {@code
 * ledger.queue.monitor.concurrency} (32, 04 §9) evaluations run at once on this instance; a
 * delivery that finds no free slot within the acquire timeout fails and the relay retries it.
 *
 * <p>Redelivery is safe (CG-3): the edge CAS ignores a balance version already recorded, and a
 * repeated level alert dedups on {@code balance.monitor:<monitor>:<version>} while undelivered.
 *
 * <p>A row written before snapshots were carried (ids only) is evaluated against the balance as it
 * is now.
 */
public class MonitorEvalDispatcher implements OutboxDispatcher {

  private final BalanceMonitorService monitors;
  private final BalanceService balances;
  private final Semaphore slots;
  private final Duration acquireTimeout;

  public MonitorEvalDispatcher(
      BalanceMonitorService monitors,
      BalanceService balances,
      int concurrency,
      Duration acquireTimeout) {
    this.monitors = monitors;
    this.balances = balances;
    this.slots = new Semaphore(concurrency);
    this.acquireTimeout = acquireTimeout;
  }

  @Override
  public OutboxEventType type() {
    return OutboxEventType.MONITOR_EVAL;
  }

  @Override
  public void dispatch(OutboxEvent event) throws InterruptedException {
    if (!slots.tryAcquire(acquireTimeout.toMillis(), TimeUnit.MILLISECONDS)) {
      throw new IllegalStateException("monitor evaluation pool is full");
    }
    try {
      monitors.evaluate(snapshot(event.payload()));
    } finally {
      slots.release();
    }
  }

  /** Free evaluation slots (for tests and diagnostics). */
  public int availableSlots() {
    return slots.availablePermits();
  }

  private BalanceSnapshot snapshot(Map<String, Object> payload) {
    if (payload.containsKey("version")) {
      return BalanceSnapshot.fromMap(payload);
    }
    Object id = payload.get("balance_id");
    if (id == null) {
      throw new IllegalArgumentException("MONITOR_EVAL payload without balance_id");
    }
    Balance b = balances.get(id.toString(), false);
    return new BalanceSnapshot(
        b.balanceId(),
        b.version(),
        b.balance(),
        b.creditBalance(),
        b.debitBalance(),
        b.inflightBalance(),
        b.inflightCreditBalance(),
        b.inflightDebitBalance());
  }
}
