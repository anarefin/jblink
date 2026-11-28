package com.jblink.ledger.service.impl;

import com.jblink.ledger.service.HookQueue;
import com.jblink.ledger.service.HookService;
import com.jblink.ledger.service.PreTransactionHooks;
import com.jblink.ledger.service.model.Hook;
import com.jblink.ledger.service.model.HookCall;
import com.jblink.ledger.service.model.HookType;
import com.jblink.ledger.service.model.Transaction;
import java.time.Clock;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * The default, non-blocking {@link PreTransactionHooks} (D-12, Jblink {@code ExecutePreHooks}):
 * each active {@code PRE_TRANSACTION} hook of the tenant is queued on the {@link HookQueue} with
 * the body rendered once, and the transaction goes on at once. Nothing a hook does, and no failure
 * to look up or queue it, reaches the transaction; failures are logged with ids only.
 */
@Component
public class QueuedPreTransactionHooks implements PreTransactionHooks {

  private static final Logger log = LoggerFactory.getLogger(QueuedPreTransactionHooks.class);

  private final HookService hooks;
  private final ObjectProvider<HookQueue> queue;
  private final Clock clock;

  public QueuedPreTransactionHooks(
      HookService hooks, ObjectProvider<HookQueue> queue, Clock clock) {
    this.hooks = hooks;
    this.queue = queue;
    this.clock = clock;
  }

  @Override
  public void beforeExecution(String tenantId, Transaction transaction) {
    HookQueue q = queue.getIfAvailable();
    if (q == null) {
      return;
    }
    List<Hook> active;
    try {
      active = hooks.active(HookType.PRE_TRANSACTION);
    } catch (RuntimeException e) {
      log.warn(
          "pre-transaction hooks of tenant {} not looked up: {}",
          tenantId,
          e.getClass().getSimpleName());
      return;
    }
    if (active.isEmpty()) {
      return;
    }
    String body;
    try {
      body = HookBodies.render(HookType.PRE_TRANSACTION, transaction, clock.instant());
    } catch (RuntimeException e) {
      log.warn("pre-transaction hook body not rendered: {}", e.getClass().getSimpleName());
      return;
    }
    for (Hook hook : active) {
      try {
        q.enqueue(
            new HookCall(
                tenantId,
                hook.hookId(),
                HookType.PRE_TRANSACTION,
                transaction.transactionId(),
                body));
      } catch (RuntimeException e) {
        log.warn(
            "pre-transaction hook {} of tenant {} not queued: {}",
            hook.hookId(),
            tenantId,
            e.getClass().getSimpleName());
      }
    }
  }
}
