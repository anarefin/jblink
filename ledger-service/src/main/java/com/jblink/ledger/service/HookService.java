package com.jblink.ledger.service;

import com.jblink.ledger.service.model.Hook;
import com.jblink.ledger.service.model.HookType;
import com.jblink.ledger.service.model.NewHook;
import java.util.List;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/**
 * The bound tenant's hooks (05 §12, 08 §2, D-5; ticket 27): stored in PostgreSQL, the active ones
 * per type cached in Redis for 5 minutes and evicted on every change.
 */
public interface HookService {

  /**
   * Registers a hook with a new {@code hook_} id.
   *
   * @throws com.jblink.ledger.common.exception.ValidationException {@code HOOK_INVALID}
   */
  Hook create(NewHook hook);

  /**
   * Replaces a hook's definition; its id, creation time and run history stay.
   *
   * @throws com.jblink.ledger.common.exception.NotFoundException {@code HOOK_NOT_FOUND}
   * @throws com.jblink.ledger.common.exception.ValidationException {@code HOOK_INVALID}
   */
  Hook update(String hookId, NewHook hook);

  /**
   * The hook {@code hookId}.
   *
   * @throws com.jblink.ledger.common.exception.NotFoundException {@code HOOK_NOT_FOUND}
   */
  Hook get(String hookId);

  /** The hook, if the bound tenant has it. */
  Optional<Hook> find(String hookId);

  /** Every hook of the tenant, or those of {@code type}, in registration order. */
  List<Hook> list(@Nullable HookType type);

  /**
   * Deletes the hook {@code hookId}.
   *
   * @throws com.jblink.ledger.common.exception.NotFoundException {@code HOOK_NOT_FOUND}
   */
  void delete(String hookId);

  /** The active hooks of {@code type} (cached, 08 §2), in registration order. */
  List<Hook> active(HookType type);

  /** Records one call of the hook (08 §2): {@code last_run}, and {@code last_success} if so. */
  void recordRun(String hookId, boolean success);

  /**
   * The body of a {@code type} hook call about the stored transaction {@code transactionId}: {@code
   * {transaction_id, hook_type, timestamp, data: <transaction>}}.
   *
   * @throws com.jblink.ledger.common.exception.NotFoundException if the transaction is not found
   */
  String body(HookType type, String transactionId);
}
