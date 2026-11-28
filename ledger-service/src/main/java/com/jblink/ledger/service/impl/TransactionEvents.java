package com.jblink.ledger.service.impl;

import com.jblink.ledger.common.util.IdGenerator;
import com.jblink.ledger.service.domain.WebhookEvents;
import com.jblink.ledger.service.model.MetadataUpdated;
import com.jblink.ledger.service.outbox.OutboxEventType;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * The ledger's own webhook events (ticket 26; 08 §1, D-2): {@code transaction.<status>}, {@code
 * ledger.created}, {@code balance.created} and {@code <entity>.metadata.updated}, one {@code
 * WEBHOOK} row each in the transaction of the change. A row carries the event name and the entity's
 * id only; the webhook dispatcher renders {@code data} from the committed entity. Its dedup key is
 * {@code <event>:<entity id>}, so a replayed write never queues a second delivery.
 */
@Component
@Transactional(propagation = Propagation.MANDATORY)
class TransactionEvents {

  /**
   * Transaction events are ordered per transaction: a queued parent and its queue copy share it.
   */
  static final String TRANSACTION_AGGREGATE = "transaction";

  /**
   * Not {@code balance}: ENQUEUE events are ordered on {@code (balance, source id)}, and a webhook
   * must never hold back a partition's tasks.
   */
  static final String BALANCE_AGGREGATE = "balance_event";

  static final String LEDGER_AGGREGATE = "ledger";

  private final OutboxWrites writes;
  private final IdGenerator ids;
  private final Clock clock;

  TransactionEvents(OutboxWrites writes, IdGenerator ids, Clock clock) {
    this.writes = writes;
    this.ids = ids;
    this.clock = clock;
  }

  /** {@code transaction.<status>} of each row written together; one fast-path publish. */
  List<Long> transactions(List<PreparedTransaction> rows) {
    List<Long> written = new ArrayList<>(rows.size());
    rows.forEach(r -> written.add(transactionRow(r)));
    return writes.publish(written);
  }

  long balanceCreated(String balanceId) {
    Map<String, Object> payload = OutboxWrites.payload(WebhookEvents.BALANCE_CREATED);
    payload.put("balance_id", balanceId);
    return writes.publish(
        writes.webhook(
            WebhookEvents.BALANCE_CREATED, BALANCE_AGGREGATE, balanceId, payload, balanceId));
  }

  long ledgerCreated(String ledgerId) {
    Map<String, Object> payload = OutboxWrites.payload(WebhookEvents.LEDGER_CREATED);
    payload.put("ledger_id", ledgerId);
    return writes.publish(
        writes.webhook(
            WebhookEvents.LEDGER_CREATED, LEDGER_AGGREGATE, ledgerId, payload, ledgerId));
  }

  /**
   * {@code <entity>.metadata.updated} (Jblink {@code metadata.go:120}), inside the update's
   * transaction (a plain listener runs synchronously in it). Each update is its own event with its
   * own {@code event_id}, which consumers deduplicate on; {@code meta_data} is the merged value
   * stored by this update.
   */
  @EventListener
  public void metadataUpdated(MetadataUpdated updated) {
    String event = WebhookEvents.metadataUpdated(updated.entity());
    String eventId = ids.next("evt");
    Map<String, Object> payload = OutboxWrites.payload(event);
    payload.put("entity", updated.entity());
    payload.put("entity_id", updated.entityId());
    payload.put("event_id", eventId);
    payload.put("timestamp", clock.instant().toString());
    payload.put("meta_data", updated.metaData());
    writes.publish(
        writes.insert(
            OutboxEventType.WEBHOOK,
            aggregateOf(updated.entity()),
            updated.entityId(),
            event + ":" + eventId,
            payload));
  }

  private long transactionRow(PreparedTransaction row) {
    String event = WebhookEvents.forStatus(row.status());
    Map<String, Object> payload = OutboxWrites.payload(event);
    payload.put("transaction_id", row.transactionId());
    String parent = row.parentTransaction();
    if (parent != null) {
      payload.put("parent_transaction_id", parent);
    }
    return writes.webhook(
        event,
        TRANSACTION_AGGREGATE,
        parent == null ? row.transactionId() : parent,
        payload,
        row.transactionId());
  }

  /** The aggregate of an entity's metadata events: that of its other webhooks. */
  private static String aggregateOf(String entity) {
    return switch (entity) {
      case "transaction" -> TRANSACTION_AGGREGATE;
      case "balance" -> BALANCE_AGGREGATE;
      case "ledger" -> LEDGER_AGGREGATE;
      default -> entity; // identity -> IdentityEvents.IDENTITY_AGGREGATE
    };
  }
}
