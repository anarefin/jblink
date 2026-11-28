package com.jblink.ledger.service.impl;

import com.jblink.ledger.persistence.repository.OutboxEventRepository;
import com.jblink.ledger.service.config.OutboxProperties;
import com.jblink.ledger.service.domain.BulkBatches;
import com.jblink.ledger.service.model.BulkResult;
import com.jblink.ledger.service.outbox.OutboxEventType;
import com.jblink.ledger.service.outbox.OutboxEventsWritten;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The {@code bulk_transaction.<status>} webhook outbox row of a batch (BK-6, 08 §1; Jblink {@code
 * bulkTransactionWebhook}), in its own database transaction of the bound tenant. The aggregate is
 * the batch, so the event never holds back a partition's ENQUEUE events (04 §8); ticket 26 delivers
 * it. Its dedup key is {@code <event>:<batch>}, so a batch reports each status once.
 */
@Service
@Transactional
public class BulkEventWriter {

  static final String AGGREGATE_TYPE = "bulk";

  private final OutboxEventRepository outbox;
  private final OutboxProperties outboxProperties;
  private final ApplicationEventPublisher events;
  private final Clock clock;

  public BulkEventWriter(
      OutboxEventRepository outbox,
      OutboxProperties outboxProperties,
      ApplicationEventPublisher events,
      Clock clock) {
    this.outbox = outbox;
    this.outboxProperties = outboxProperties;
    this.events = events;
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
    long id =
        outbox.insert(
            OutboxEventType.WEBHOOK.name(),
            AGGREGATE_TYPE,
            batchId,
            event + ":" + batchId,
            payload,
            outboxProperties.maxAttempts());
    events.publishEvent(new OutboxEventsWritten(List.of(id)));
  }
}
