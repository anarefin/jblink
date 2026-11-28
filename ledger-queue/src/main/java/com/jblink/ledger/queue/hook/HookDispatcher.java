package com.jblink.ledger.queue.hook;

import com.jblink.ledger.service.HookQueue;
import com.jblink.ledger.service.HookService;
import com.jblink.ledger.service.model.HookCall;
import com.jblink.ledger.service.model.HookType;
import com.jblink.ledger.service.outbox.OutboxDispatcher;
import com.jblink.ledger.service.outbox.OutboxEvent;
import com.jblink.ledger.service.outbox.OutboxEventType;

/**
 * Delivers {@code HOOK} outbox events (08 §2; ticket 27) onto {@code ledger:q:hook}: the body is
 * rendered here, once, from the committed transaction, so every attempt of the call sends the same
 * bytes. Runs with the event's tenant bound (the relay does that); the HTTP call happens on the
 * hook workers, never on the relay.
 */
public class HookDispatcher implements OutboxDispatcher {

  private final HookService hooks;
  private final HookQueue queue;

  public HookDispatcher(HookService hooks, HookQueue queue) {
    this.hooks = hooks;
    this.queue = queue;
  }

  @Override
  public OutboxEventType type() {
    return OutboxEventType.HOOK;
  }

  @Override
  public void dispatch(OutboxEvent event) {
    String hookId = required(event, "hook_id");
    String transactionId = required(event, "transaction_id");
    HookType type =
        HookType.parse(required(event, "hook_type"))
            .orElseThrow(() -> new IllegalArgumentException("unknown hook_type"));
    queue.enqueue(
        new HookCall(
            event.tenantId(), hookId, type, transactionId, hooks.body(type, transactionId)));
  }

  private static String required(OutboxEvent event, String key) {
    Object value = event.payload().get(key);
    if (value == null) {
      throw new IllegalArgumentException("the hook outbox payload has no " + key);
    }
    return value.toString();
  }
}
