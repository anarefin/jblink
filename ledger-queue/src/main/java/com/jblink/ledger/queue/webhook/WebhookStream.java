package com.jblink.ledger.queue.webhook;

/**
 * The webhook delivery queue (08 §1, 04 §3.1; ticket 26): its entry fields and metrics. Its Redis
 * keys (global, the entries name their tenant; ruling 9) are {@code
 * RedisKeys.Global.webhookStream}, {@code webhookDelayed} and {@code webhookDeadLetters}.
 */
public final class WebhookStream {

  public static final String TENANT_ID = "tenant_id";
  public static final String EVENT = "event";
  public static final String OUTBOX_ID = "outbox_id";
  public static final String ATTEMPT = "attempt";
  public static final String BODY = "body";
  public static final String ERROR = "error";

  /** {@code ledger.webhook.delivery.total{outcome}} (09 §2). */
  public static final String DELIVERY_METRIC = "ledger.webhook.delivery.total";

  /** Deliveries dead-lettered after their last attempt (08 §1). */
  public static final String FAILED_METRIC = "ledger.webhook.failed";

  public static final String DELIVERED = "delivered";
  public static final String RETRIED = "retried";
  public static final String DEAD_LETTERED = "dead_lettered";
  public static final String NO_TARGET = "no_target";
  public static final String MALFORMED = "malformed";

  private WebhookStream() {}
}
