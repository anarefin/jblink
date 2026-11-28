package com.jblink.ledger.service.impl;

import com.jblink.ledger.common.util.IdGenerator;
import com.jblink.ledger.persistence.entity.BalanceEntity;
import com.jblink.ledger.persistence.repository.OutboxEventRepository;
import com.jblink.ledger.service.config.OutboxProperties;
import com.jblink.ledger.service.domain.Lineage;
import com.jblink.ledger.service.domain.WebhookEvents;
import com.jblink.ledger.service.model.MetadataUpdated;
import com.jblink.ledger.service.outbox.OutboxEventType;
import com.jblink.ledger.service.outbox.OutboxEventsWritten;
import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * The ledger's event writer (ticket 26; D-2, CG-3, 04 §8): one {@code WEBHOOK} outbox row per
 * catalogued event (08 §1), written in the transaction of the change itself, so the event exists if
 * and only if the change commits. Each call publishes {@link OutboxEventsWritten} for the
 * after-commit fast path.
 *
 * <p>A row carries the event name and the entity's id only; the webhook dispatcher renders {@code
 * data} from the committed entity. Its dedup key is {@code <event>:<entity id>}, so a replayed
 * write never queues a second delivery of the same event.
 *
 * <p>This is the single collaborator the commit points call: later tickets (hooks 27, monitors 28,
 * search 33, lineage 37) add their methods here rather than lines to the writers.
 */
@Component
@Transactional(propagation = Propagation.MANDATORY)
public class LedgerEvents {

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
  static final String IDENTITY_AGGREGATE = "identity";

  /**
   * Lineage events (ticket 37) are not ordered by the relay: the processor itself waits for a
   * balance's earlier unfinished lineage events (08 §6).
   */
  static final String LINEAGE_AGGREGATE = "lineage";

  static final String EVENT = "event";

  private final OutboxEventRepository outbox;
  private final OutboxProperties properties;
  private final ApplicationEventPublisher events;
  private final IdGenerator ids;
  private final Clock clock;

  public LedgerEvents(
      OutboxEventRepository outbox,
      OutboxProperties properties,
      ApplicationEventPublisher events,
      IdGenerator ids,
      Clock clock) {
    this.outbox = outbox;
    this.properties = properties;
    this.events = events;
    this.ids = ids;
    this.clock = clock;
  }

  /**
   * {@code transaction.<status>} for a row just written (applied, inflight, queued, scheduled,
   * ...). Returns the outbox id.
   */
  public long transaction(PreparedTransaction row) {
    return publish(List.of(transactionRow(row))).getFirst();
  }

  /** {@link #transaction} for several rows written together; one fast-path publish. */
  public List<Long> transactions(List<PreparedTransaction> rows) {
    if (rows.isEmpty()) {
      return List.of();
    }
    List<Long> written = new ArrayList<>(rows.size());
    rows.forEach(r -> written.add(transactionRow(r)));
    return publish(written);
  }

  /** {@code balance.created}, including an indicator balance created on the fly. */
  public long balanceCreated(String balanceId) {
    Map<String, Object> payload = payload(WebhookEvents.BALANCE_CREATED);
    payload.put("balance_id", balanceId);
    return publish(
            List.of(insert(WebhookEvents.BALANCE_CREATED, BALANCE_AGGREGATE, balanceId, payload)))
        .getFirst();
  }

  /** {@code ledger.created}. */
  public long ledgerCreated(String ledgerId) {
    Map<String, Object> payload = payload(WebhookEvents.LEDGER_CREATED);
    payload.put("ledger_id", ledgerId);
    return publish(
            List.of(insert(WebhookEvents.LEDGER_CREATED, LEDGER_AGGREGATE, ledgerId, payload)))
        .getFirst();
  }

  /** {@code identity.created} (ticket 29). */
  public long identityCreated(String identityId) {
    Map<String, Object> payload = payload(WebhookEvents.IDENTITY_CREATED);
    payload.put("identity_id", identityId);
    return publish(
            List.of(
                insert(WebhookEvents.IDENTITY_CREATED, IDENTITY_AGGREGATE, identityId, payload)))
        .getFirst();
  }

  /**
   * {@code <entity>.metadata.updated} (Blnk {@code metadata.go:120}), inside the update's
   * transaction (a plain listener runs synchronously in it). Each update is its own event with its
   * own {@code event_id}, which consumers deduplicate on; {@code meta_data} is the merged value
   * stored by this update.
   */
  @EventListener
  public void metadataUpdated(MetadataUpdated updated) {
    String event = WebhookEvents.metadataUpdated(updated.entity());
    String eventId = ids.next("evt");
    Map<String, Object> payload = payload(event);
    payload.put("entity", updated.entity());
    payload.put("entity_id", updated.entityId());
    payload.put("event_id", eventId);
    payload.put("timestamp", clock.instant().toString());
    payload.put("meta_data", updated.metaData());
    publish(
        List.of(
            outbox.insert(
                OutboxEventType.WEBHOOK.name(),
                aggregateOf(updated.entity()),
                updated.entityId(),
                event + ":" + eventId,
                payload,
                properties.maxAttempts())));
  }

  /**
   * The {@code LINEAGE} event (ticket 37; 08 §6, D-2) of an applied row whose source is tracked, or
   * whose destination is tracked and which names a {@code BLNK_LINEAGE_PROVIDER}; nothing
   * otherwise. Deduplicated by {@code transaction_id}. Returns the outbox id, or {@code null} when
   * no event was needed.
   */
  public @Nullable Long lineage(
      PreparedTransaction row, BalanceEntity source, BalanceEntity destination) {
    String provider = Lineage.provider(row.metaData());
    Lineage.Type type =
        Lineage.typeOf(provider, source.isTrackFundLineage(), destination.isTrackFundLineage());
    if (type == null) {
      return null;
    }
    Map<String, Object> payload = new LinkedHashMap<>();
    payload.put("transaction_id", row.transactionId());
    payload.put("lineage_type", type.wire());
    payload.put("source_balance_id", source.getBalanceId());
    payload.put("destination_balance_id", destination.getBalanceId());
    payload.put("provider", provider == null ? "" : provider);
    payload.put("inflight", row.inflight());
    return publish(
            List.of(
                outbox.insert(
                    OutboxEventType.LINEAGE.name(),
                    LINEAGE_AGGREGATE,
                    row.transactionId(),
                    row.transactionId(),
                    payload,
                    properties.maxAttempts())))
        .getFirst();
  }

  private long transactionRow(PreparedTransaction row) {
    String event = WebhookEvents.forStatus(row.status());
    Map<String, Object> payload = payload(event);
    payload.put("transaction_id", row.transactionId());
    String parent = row.parentTransaction();
    if (parent != null) {
      payload.put("parent_transaction_id", parent);
    }
    return insert(
        event,
        TRANSACTION_AGGREGATE,
        parent == null ? row.transactionId() : parent,
        payload,
        row.transactionId());
  }

  private long insert(
      String event, String aggregateType, String aggregateId, Map<String, Object> payload) {
    return insert(event, aggregateType, aggregateId, payload, aggregateId);
  }

  private long insert(
      String event,
      String aggregateType,
      String aggregateId,
      Map<String, Object> payload,
      String entityId) {
    return outbox.insert(
        OutboxEventType.WEBHOOK.name(),
        aggregateType,
        aggregateId,
        event + ":" + entityId,
        payload,
        properties.maxAttempts());
  }

  private List<Long> publish(List<Long> written) {
    events.publishEvent(new OutboxEventsWritten(written));
    return written;
  }

  private static Map<String, Object> payload(String event) {
    Map<String, Object> payload = new LinkedHashMap<>();
    payload.put(EVENT, event);
    return payload;
  }

  private static String aggregateOf(String entity) {
    return switch (entity) {
      case "transaction" -> TRANSACTION_AGGREGATE;
      case "balance" -> BALANCE_AGGREGATE;
      case "ledger" -> LEDGER_AGGREGATE;
      default -> entity;
    };
  }
}
