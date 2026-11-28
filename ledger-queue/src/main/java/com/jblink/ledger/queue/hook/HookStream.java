package com.jblink.ledger.queue.hook;

/**
 * The hook call queue (08 §2; ticket 27): its entry fields and metrics. Its Redis keys (global,
 * each entry names its tenant; ruling 9) are {@code RedisKeys.Global.hookStream} and {@code
 * hookDelayed}.
 */
public final class HookStream {

  public static final String TENANT_ID = "tenant_id";
  public static final String HOOK_ID = "hook_id";
  public static final String HOOK_TYPE = "hook_type";
  public static final String TRANSACTION_ID = "transaction_id";
  public static final String ATTEMPT = "attempt";
  public static final String BODY = "body";

  /** {@code ledger.hook.calls.total{type, outcome}}. */
  public static final String CALLS_METRIC = "ledger.hook.calls.total";

  public static final String SUCCEEDED = "succeeded";
  public static final String RETRIED = "retried";
  public static final String FAILED = "failed";

  /** The hook was deleted or deactivated before the call: never called. */
  public static final String SKIPPED = "skipped";

  public static final String MALFORMED = "malformed";

  /** The request headers naming the hook (08 §2). */
  public static final String HOOK_ID_HEADER = "X-Hook-ID";

  public static final String HOOK_TYPE_HEADER = "X-Hook-Type";

  private HookStream() {}
}
