package com.jblink.ledger.service;

import com.jblink.ledger.service.outbox.OutboxEvent;
import com.jblink.ledger.service.outbox.OutboxEventType;
import java.time.Duration;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The relay's state changes on {@code ledger.outbox_events} (04 §8), each in its own short {@code
 * ledger_admin} transaction across all tenants. Events are written by the services whose change
 * they belong to, in that change's transaction.
 */
public interface OutboxService {

  /** Claims up to {@code limit} due events of {@code types} (FOR UPDATE SKIP LOCKED), by id. */
  List<OutboxEvent> claimDue(Set<OutboxEventType> types, int limit, Duration lease);

  /** Claims those of {@code ids} still pending and unclaimed (the after-commit fast path). */
  List<OutboxEvent> claim(Collection<Long> ids, Set<OutboxEventType> types, Duration lease);

  void completed(long id);

  /** The event is due again after {@code backoff}; no attempt is counted (an OutboxDeferral). */
  void defer(long id, String reason, Duration backoff);

  /** Counts a failed attempt; the event is due again after {@code backoff}. */
  void retryLater(long id, String error, Duration backoff);

  /** Counts the final failed attempt: the event becomes {@code failed}. */
  void failed(long id, String error);

  /** Returns claimed events untouched. */
  void release(Collection<Long> ids);

  /** Deletes up to {@code limit} events completed longer than {@code retention} ago. */
  int purgeCompleted(Duration retention, int limit);

  /** Undelivered events per type. */
  Map<OutboxEventType, Long> undelivered();
}
