package com.jblink.ledger.service.impl;

import com.jblink.ledger.common.enums.TransactionStatus;
import com.jblink.ledger.service.HookService;
import com.jblink.ledger.service.model.Hook;
import com.jblink.ledger.service.model.HookType;
import com.jblink.ledger.service.outbox.OutboxEventType;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Ticket 27 (08 §2, 03 §4 step 9): one {@code HOOK} row per active {@code POST_TRANSACTION} hook of
 * the bound tenant for each row that has executed (applied, inflight, void or rejected; a queued or
 * scheduled parent has not), in the transaction of the ledger write. The payload is {@code
 * {hook_id, hook_type, transaction_id}}; delivery renders the body from the committed row. Its
 * dedup key {@code <hook id>:<transaction id>} makes a replayed write call each hook once.
 */
@Component
@Transactional(propagation = Propagation.MANDATORY)
class HookEvents {

  /** Hook calls are ordered per transaction, apart from its webhooks. */
  static final String HOOK_AGGREGATE = "hook";

  /** The statuses of a row that has executed (Jblink runs post hooks after execution). */
  static final Set<TransactionStatus> EXECUTED =
      Set.of(
          TransactionStatus.APPLIED,
          TransactionStatus.INFLIGHT,
          TransactionStatus.VOID,
          TransactionStatus.REJECTED);

  private final OutboxWrites writes;
  private final HookService hooks;

  HookEvents(OutboxWrites writes, HookService hooks) {
    this.writes = writes;
    this.hooks = hooks;
  }

  /** The hook rows of {@code rows}: none when the tenant has no active post hooks. */
  List<Long> postTransaction(List<PreparedTransaction> rows) {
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
            writes.insert(
                OutboxEventType.HOOK,
                HOOK_AGGREGATE,
                row.transactionId(),
                hook.hookId() + ":" + row.transactionId(),
                payload));
      }
    }
    return writes.publish(written);
  }
}
