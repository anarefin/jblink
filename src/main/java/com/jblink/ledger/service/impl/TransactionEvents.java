package com.jblink.ledger.service.impl;

import com.jblink.ledger.common.util.IdGenerator;
import com.jblink.ledger.service.domain.LedgerEventNames;
import com.jblink.ledger.service.model.Balance;
import com.jblink.ledger.service.model.Ledger;
import com.jblink.ledger.service.model.MetadataUpdated;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * The ledger's own events (08 §1): {@code transaction.<status>}, {@code ledger.created}, {@code
 * balance.created} and {@code <entity>.metadata.updated}, each handed to the {@link
 * LedgerEventSink} in the transaction of the change. An event carries its name and the entity's id;
 * its dedup key is {@code <event>:<entity id>}, so a replayed write reports it once.
 *
 * <p>jledger ticket 03 removed the {@code WEBHOOK} outbox rows these used to be; ticket 10 makes
 * the sink write {@code ledger_events}.
 */
@Component
@Transactional(propagation = Propagation.MANDATORY)
class TransactionEvents {

  /**
   * Transaction events are ordered per transaction: a queued parent and its queue copy share it.
   */
  static final String TRANSACTION_AGGREGATE = "transaction";

  /** Not {@code balance}, the aggregate of ENQUEUE outbox events. */
  static final String BALANCE_AGGREGATE = "balance_event";

  static final String LEDGER_AGGREGATE = "ledger";

  private final LedgerEventSink sink;
  private final IdGenerator ids;
  private final Clock clock;

  TransactionEvents(LedgerEventSink sink, IdGenerator ids, Clock clock) {
    this.sink = sink;
    this.ids = ids;
    this.clock = clock;
  }

  /** {@code transaction.<status>} of each row written together. */
  void transactions(List<PreparedTransaction> rows) {
    rows.forEach(this::transactionRow);
  }

  /**
   * {@code transaction.rejected} of a queue copy the worker rejected (03 §14). Ordered on the copy
   * itself (ticket 15), unlike the copy's other events, which follow the queued parent.
   */
  void rejected(PreparedTransaction copy) {
    String event = LedgerEventNames.forStatus(copy.status());
    sink.emit(
        event,
        TRANSACTION_AGGREGATE,
        copy.transactionId(),
        event + ":" + copy.transactionId(),
        transactionPayload(event, copy));
  }

  void balanceCreated(Balance balance) {
    String balanceId = balance.balanceId();
    Map<String, Object> payload = OutboxWrites.payload(LedgerEventNames.BALANCE_CREATED);
    payload.put("balance_id", balanceId);
    payload.put("data", EntitySnapshots.balance(balance));
    sink.emit(
        LedgerEventNames.BALANCE_CREATED,
        BALANCE_AGGREGATE,
        balanceId,
        LedgerEventNames.BALANCE_CREATED + ":" + balanceId,
        payload);
  }

  void ledgerCreated(Ledger ledger) {
    String ledgerId = ledger.ledgerId();
    Map<String, Object> payload = OutboxWrites.payload(LedgerEventNames.LEDGER_CREATED);
    payload.put("ledger_id", ledgerId);
    payload.put("data", EntitySnapshots.ledger(ledger));
    sink.emit(
        LedgerEventNames.LEDGER_CREATED,
        LEDGER_AGGREGATE,
        ledgerId,
        LedgerEventNames.LEDGER_CREATED + ":" + ledgerId,
        payload);
  }

  /**
   * {@code <entity>.metadata.updated} (Jblink {@code metadata.go:120}), inside the update's
   * transaction (a plain listener runs synchronously in it). Each update is its own event with its
   * own {@code event_id}, which consumers deduplicate on; {@code meta_data} is the merged value
   * stored by this update.
   */
  @EventListener
  public void metadataUpdated(MetadataUpdated updated) {
    String event = LedgerEventNames.metadataUpdated(updated.entity());
    String eventId = ids.next("evt");
    Map<String, Object> payload = OutboxWrites.payload(event);
    payload.put("entity", updated.entity());
    payload.put("entity_id", updated.entityId());
    payload.put("event_id", eventId);
    payload.put("timestamp", clock.instant().toString());
    payload.put("meta_data", updated.metaData());
    sink.emit(
        event, aggregateOf(updated.entity()), updated.entityId(), event + ":" + eventId, payload);
  }

  private void transactionRow(PreparedTransaction row) {
    String event = LedgerEventNames.forStatus(row.status());
    String parent = row.parentTransaction();
    sink.emit(
        event,
        TRANSACTION_AGGREGATE,
        parent == null ? row.transactionId() : parent,
        event + ":" + row.transactionId(),
        transactionPayload(event, row));
  }

  private static Map<String, Object> transactionPayload(String event, PreparedTransaction row) {
    Map<String, Object> payload = OutboxWrites.payload(event);
    payload.put("transaction_id", row.transactionId());
    String parent = row.parentTransaction();
    if (parent != null) {
      payload.put("parent_transaction_id", parent);
    }
    // jledger 10: the transaction as committed, kept with the event.
    payload.put("data", TransactionSnapshots.of(row));
    return payload;
  }

  /** The aggregate of an entity's metadata events: that of its other events. */
  private static String aggregateOf(String entity) {
    return switch (entity) {
      case "transaction" -> TRANSACTION_AGGREGATE;
      case "balance" -> BALANCE_AGGREGATE;
      case "ledger" -> LEDGER_AGGREGATE;
      default -> entity;
    };
  }
}
