package com.jblink.ledger.service.impl;

import com.jblink.ledger.service.domain.BalanceSnapshot;
import com.jblink.ledger.service.domain.LedgerEventNames;
import com.jblink.ledger.service.model.BalanceMonitor;
import com.jblink.ledger.service.outbox.OutboxEventType;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Balance monitor events (ticket 28; 08 §3, 03 §4 step 9). */
@Component
@Transactional(propagation = Propagation.MANDATORY)
class MonitorEvents {

  /**
   * Monitor evaluations and alerts get their own aggregate type, so a failing one never holds back
   * a balance's ENQUEUE events (ordered on {@code balance}).
   */
  static final String MONITOR_AGGREGATE = "balance_monitor";

  private final OutboxWrites writes;
  private final LedgerEventSink sink;

  MonitorEvents(OutboxWrites writes, LedgerEventSink sink) {
    this.writes = writes;
    this.sink = sink;
  }

  /**
   * One {@code MONITOR_EVAL} row per balance a commit wrote, carrying its amounts and {@code
   * version} as of that write, so the relay evaluates its monitors against exactly that balance.
   * The dedup key {@code <balance>:<version>[:<transaction>]} names the write.
   */
  List<Long> evaluations(@Nullable String transactionId, List<BalanceSnapshot> balances) {
    if (balances.isEmpty()) {
      return List.of();
    }
    List<Long> written = new ArrayList<>(balances.size());
    for (BalanceSnapshot b : balances) {
      Map<String, Object> payload = new LinkedHashMap<>(b.toMap());
      if (transactionId != null) {
        payload.put("transaction_id", transactionId);
      }
      written.add(
          writes.insert(
              OutboxEventType.MONITOR_EVAL,
              MONITOR_AGGREGATE,
              b.balanceId(),
              // Jledger 14 (D-114): concurrent writes to a hot balance's shards can see one
              // aggregate version, so the writing transaction is part of the key.
              b.balanceId()
                  + ":"
                  + b.version()
                  + (transactionId == null ? "" : ":" + transactionId),
              payload));
    }
    return writes.publish(written);
  }

  /**
   * {@code balance.monitor} for a monitor that fired on {@code balance}, emitted in the
   * evaluation's transaction (the edge CAS commits with it, 08 §3): the monitor (never its {@code
   * call_back_url}) plus the balance snapshot that triggered it. Dedup {@code
   * balance.monitor:<monitor>:<balance version>}. jledger ticket 03: this was a {@code WEBHOOK}
   * outbox row; it goes to the {@link LedgerEventSink} for ticket 10.
   */
  void alert(BalanceMonitor monitor, BalanceSnapshot balance) {
    Map<String, Object> payload = OutboxWrites.payload(LedgerEventNames.BALANCE_MONITOR);
    payload.put("monitor_id", monitor.monitorId());
    payload.put("balance_id", balance.balanceId());
    payload.put("data", BalanceMonitorJson.eventData(monitor, balance));
    sink.emit(
        LedgerEventNames.BALANCE_MONITOR,
        MONITOR_AGGREGATE,
        monitor.monitorId(),
        LedgerEventNames.BALANCE_MONITOR + ":" + monitor.monitorId() + ":" + balance.version(),
        payload);
  }
}
