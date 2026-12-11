package com.jblink.ledger.service.impl;

import com.jblink.ledger.service.domain.BulkBatches;
import com.jblink.ledger.service.model.BulkResult;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The {@code bulk_transaction.<status>} event of a batch (BK-6, 08 §1; Jblink {@code
 * bulkTransactionWebhook}), in its own database transaction of the bound tenant, ordered on the
 * batch. Its dedup key is {@code <event>:<batch>}, so a batch reports each status once. jledger
 * ticket 03: this was a {@code WEBHOOK} outbox row; it goes to the {@link LedgerEventSink} until
 * ticket 10 writes {@code ledger_events}.
 */
@Service
@Transactional
public class BulkEventWriter {

  static final String AGGREGATE_TYPE = "bulk";

  private final LedgerEventSink sink;
  private final Clock clock;

  BulkEventWriter(LedgerEventSink sink, Clock clock) {
    this.sink = sink;
    this.clock = clock;
  }

  /**
   * Writes the event.
   *
   * @param transactionCount reported unless the status is {@code failed}
   * @param error reported for {@code failed} only
   */
  public void write(String batchId, String status, int transactionCount, @Nullable String error) {
    String event = BulkBatches.EVENT_PREFIX + status;
    Map<String, Object> payload = new LinkedHashMap<>();
    payload.put("event", event);
    payload.put("batch_id", batchId);
    payload.put("status", status);
    payload.put("timestamp", clock.instant().toString());
    if (BulkResult.FAILED.equals(status)) {
      if (error != null && !error.isEmpty()) {
        payload.put("error", error);
      }
    } else {
      payload.put("transaction_count", transactionCount);
    }
    sink.emit(event, AGGREGATE_TYPE, batchId, event + ":" + batchId, payload);
  }
}
