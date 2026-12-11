package com.jblink.ledger.service.impl;

import com.jblink.ledger.persistence.repository.BulkBatchRepository;
import com.jblink.ledger.service.domain.BulkBatches;
import com.jblink.ledger.service.model.BulkResult;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The {@code bulk_transaction.<status>} event of a batch (BK-6, 08 §1; Jblink {@code
 * bulkTransactionWebhook}), in its own database transaction of the bound tenant, ordered on the
 * batch. Its dedup key is {@code <event>:<batch>}, so a batch reports each status once; its {@code
 * data} is the batch as finished (jledger 11). As in the upstream product Blnk, only a {@code
 * run_async} batch (and an atomic batch whose queued items fail) is reported: a synchronous batch
 * answers in the response.
 */
@Service
@Transactional
public class BulkEventWriter {

  static final String AGGREGATE_TYPE = "bulk";

  private final LedgerEventSink sink;
  private final BulkBatchRepository batches;
  private final Clock clock;

  BulkEventWriter(LedgerEventSink sink, BulkBatchRepository batches, Clock clock) {
    this.sink = sink;
    this.batches = batches;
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
    payload.put("data", snapshot(batchId, status, transactionCount, error));
    sink.emit(event, AGGREGATE_TYPE, batchId, event + ":" + batchId, payload);
  }

  /**
   * The batch as this transaction sees it (jledger 11, D-111.2): its outcome plus how many of its
   * item rows are in each status (a queued item counts with its queue copy's status once a worker
   * wrote one). The items themselves are not listed, since a batch may hold 10,000 of them.
   */
  private Map<String, Object> snapshot(
      String batchId, String status, int transactionCount, @Nullable String error) {
    Map<String, Object> data = new LinkedHashMap<>();
    data.put("batch_id", batchId);
    data.put("status", status);
    data.put("transaction_count", transactionCount);
    if (error != null && !error.isEmpty()) {
      data.put("error", error);
    }
    Map<String, Integer> byStatus = new TreeMap<>();
    for (BulkBatchRepository.Item item : batches.items(batchId)) {
      String effective = item.copyStatus() != null ? item.copyStatus() : item.status();
      byStatus.merge(effective, 1, Integer::sum);
    }
    data.put("transactions", byStatus);
    return data;
  }
}
