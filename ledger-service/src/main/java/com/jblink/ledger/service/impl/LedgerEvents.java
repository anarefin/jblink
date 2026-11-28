package com.jblink.ledger.service.impl;

import com.jblink.ledger.common.enums.TransactionStatus;
import com.jblink.ledger.common.util.IdGenerator;
import com.jblink.ledger.persistence.entity.BalanceEntity;
import com.jblink.ledger.persistence.repository.OutboxEventRepository;
import com.jblink.ledger.service.HookService;
import com.jblink.ledger.service.config.OutboxProperties;
import com.jblink.ledger.service.domain.BalanceSnapshot;
import com.jblink.ledger.service.domain.Lineage;
import com.jblink.ledger.service.domain.WebhookEvents;
import com.jblink.ledger.service.model.BalanceMonitor;
import com.jblink.ledger.service.model.Hook;
import com.jblink.ledger.service.model.HookType;
import com.jblink.ledger.service.model.MetadataUpdated;
import com.jblink.ledger.service.outbox.OutboxEventType;
import com.jblink.ledger.service.outbox.OutboxEventsWritten;
import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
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

  /**
   * Ticket 28: monitor evaluations and alerts get their own aggregate type, so a failing one never
   * holds back a balance's ENQUEUE events (ordered on {@code balance}).
   */
  static final String MONITOR_AGGREGATE = "balance_monitor";

  /** Hook calls are ordered per transaction, apart from its webhooks (ticket 27). */
  static final String HOOK_AGGREGATE = "hook";

  /** The statuses of a row that has executed (Blnk runs post hooks after execution). */
  static final Set<TransactionStatus> EXECUTED =
      Set.of(
          TransactionStatus.APPLIED,
          TransactionStatus.INFLIGHT,
          TransactionStatus.VOID,
          TransactionStatus.REJECTED);

  static final String EVENT = "event";

  private final OutboxEventRepository outbox;
  private final OutboxProperties properties;
  private final ApplicationEventPublisher events;
  private final IdGenerator ids;
  private final Clock clock;
  private final HookService hooks;

  public LedgerEvents(
      OutboxEventRepository outbox,
      OutboxProperties properties,
      ApplicationEventPublisher events,
      IdGenerator ids,
      Clock clock,
      HookService hooks) {
    this.hooks = hooks;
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
    long id = publish(List.of(transactionRow(row))).getFirst();
    postTransactionHooks(List.of(row));
    return id;
  }

  /** {@link #transaction} for several rows written together; one fast-path publish. */
  public List<Long> transactions(List<PreparedTransaction> rows) {
    if (rows.isEmpty()) {
      return List.of();
    }
    List<Long> written = new ArrayList<>(rows.size());
    rows.forEach(r -> written.add(transactionRow(r)));
    publish(written);
    postTransactionHooks(rows);
    return written;
  }

  /**
   * Ticket 27 (08 §2, 03 §4 step 9): one {@code HOOK} row per active {@code POST_TRANSACTION} hook
   * of the bound tenant for each row that has executed (applied, inflight, void or rejected; a
   * queued or scheduled parent has not), in the transaction of the ledger write. The payload is
   * {@code {hook_id, hook_type, transaction_id}}; delivery renders the body from the committed row.
   * Its dedup key {@code <hook id>:<transaction id>} makes a replayed write call each hook once.
   *
   * @return the outbox ids written (none when the tenant has no active post hooks)
   */
  public List<Long> postTransactionHooks(List<PreparedTransaction> rows) {
    List<PreparedTransaction> executed =
        rows.stream().filter(r -> EXECUTED.contains(r.status())).toList();
    if (executed.isEmpty()) {
      return List.of();
    }
    List<Hook> active = hooks.active(HookType.POST_TRANSACTION);
    if (active.isEmpty()) {
      return List.of();
    }
    List<Long> written = new ArrayList<>(executed.size() * active.size());
    for (PreparedTransaction row : executed) {
      for (Hook hook : active) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("hook_id", hook.hookId());
        payload.put("hook_type", HookType.POST_TRANSACTION.name());
        payload.put("transaction_id", row.transactionId());
        written.add(
            outbox.insert(
                OutboxEventType.HOOK.name(),
                HOOK_AGGREGATE,
                row.transactionId(),
                hook.hookId() + ":" + row.transactionId(),
                payload,
                properties.maxAttempts()));
      }
    }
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

  /**
   * Ticket 38 (08 §6): the {@code shadow_commit} or {@code shadow_void} {@code LINEAGE} event of a
   * commit or void {@code child} of the inflight {@code leg}, when the leg has lineage (its shadows
   * follow it); nothing otherwise. The dedup key is the work id {@code <leg>_<child>_<type>}, so
   * each commit is followed once. The aggregate is the leg, as for its own lineage event, so the
   * relay never delivers the follow-up before the event that posts the shadows.
   *
   * @param amount the part of the leg this child settled, in minor units
   * @param settlesRest whether nothing of the leg stays inflight after it
   * @return the outbox id, or {@code null} when no event was needed
   */
  public @Nullable Long shadowWork(
      PreparedTransaction leg,
      PreparedTransaction child,
      boolean commit,
      java.math.BigInteger amount,
      boolean settlesRest,
      BalanceEntity source,
      BalanceEntity destination) {
    if (!Lineage.needsShadowWork(
        leg.metaData(), source.isTrackFundLineage(), destination.isTrackFundLineage())) {
      return null;
    }
    String type = commit ? Lineage.SHADOW_COMMIT : Lineage.SHADOW_VOID;
    String provider = Lineage.provider(leg.metaData());
    Map<String, Object> payload = new LinkedHashMap<>();
    payload.put("transaction_id", leg.transactionId());
    payload.put("lineage_type", type);
    payload.put("commit_id", child.transactionId());
    payload.put("precise_amount", amount);
    payload.put("final", settlesRest);
    payload.put("source_balance_id", source.getBalanceId());
    payload.put("destination_balance_id", destination.getBalanceId());
    payload.put("provider", provider == null ? "" : provider);
    payload.put("inflight", false);
    return publish(
            List.of(
                outbox.insert(
                    OutboxEventType.LINEAGE.name(),
                    LINEAGE_AGGREGATE,
                    leg.transactionId(),
                    Lineage.shadowWorkId(leg.transactionId(), child.transactionId(), type),
                    payload,
                    properties.maxAttempts())))
        .getFirst();
  }

  /**
   * Ticket 28 (08 §3, 03 §4 step 9): one {@code MONITOR_EVAL} row per balance a commit wrote,
   * carrying its amounts and {@code version} as of that write, so the relay evaluates its monitors
   * against exactly that balance. The dedup key {@code <balance>:<version>} names the write.
   *
   * @param transactionId the row the write applied, when there is a single one (for tracing)
   */
  public List<Long> monitorEvaluations(
      @Nullable String transactionId, List<BalanceSnapshot> balances) {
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
          outbox.insert(
              OutboxEventType.MONITOR_EVAL.name(),
              MONITOR_AGGREGATE,
              b.balanceId(),
              b.balanceId() + ":" + b.version(),
              payload,
              properties.maxAttempts()));
    }
    return publish(written);
  }

  /**
   * Ticket 28: {@code balance.monitor} for a monitor that fired on {@code balance}, written in the
   * evaluation's transaction (the edge CAS commits with it, 08 §3). The body is frozen here: the
   * monitor (never its {@code call_back_url}) plus the balance snapshot that triggered it. Dedup
   * {@code balance.monitor:<monitor>:<balance version>}.
   */
  public long balanceMonitor(BalanceMonitor monitor, BalanceSnapshot balance) {
    Map<String, Object> payload = payload(WebhookEvents.BALANCE_MONITOR);
    payload.put("monitor_id", monitor.monitorId());
    payload.put("balance_id", balance.balanceId());
    payload.put("data", BalanceMonitorJson.webhookData(monitor, balance));
    return publish(
            List.of(
                outbox.insert(
                    OutboxEventType.WEBHOOK.name(),
                    MONITOR_AGGREGATE,
                    monitor.monitorId(),
                    WebhookEvents.BALANCE_MONITOR
                        + ":"
                        + monitor.monitorId()
                        + ":"
                        + balance.version(),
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
