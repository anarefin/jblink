package com.jblink.ledger.queue.producer;

/**
 * The webhook delivery queue (08 §1, 04 §3.1; ticket 26): its Redis keys (ruling 9: global, the
 * entries name their tenant), entry fields and metrics.
 */
public final class WebhookStream {

  /** The delivery stream ({@code BLNK_QUEUE_WEBHOOK}). */
  public static final String STREAM = "ledger:q:webhook";

  /** The backoff ZSET of failed deliveries waiting for their next attempt. */
  public static final String DELAYED = "ledger:q:webhook-delayed";

  /** Deliveries that failed their last attempt; operators inspect and re-drive them. */
  public static final String DEAD_LETTERS = "ledger:q:webhook:dlq";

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
