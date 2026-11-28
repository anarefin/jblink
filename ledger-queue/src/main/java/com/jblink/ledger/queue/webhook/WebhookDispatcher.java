package com.jblink.ledger.queue.webhook;

import com.jblink.ledger.common.util.RedisKeys;
import com.jblink.ledger.service.TenantService;
import com.jblink.ledger.service.WebhookBodies;
import com.jblink.ledger.service.metrics.LedgerMetrics;
import com.jblink.ledger.service.outbox.OutboxDispatcher;
import com.jblink.ledger.service.outbox.OutboxEvent;
import com.jblink.ledger.service.outbox.OutboxEventType;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.LinkedHashMap;
import java.util.Map;
import org.redisson.api.RedissonClient;
import org.redisson.api.stream.StreamAddArgs;
import org.redisson.client.codec.StringCodec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Delivers {@code WEBHOOK} outbox events (08 §1, 04 §3.2; ticket 26) onto the webhook delivery
 * queue {@code ledger:q:webhook}: the body {@code {"event", "data"}} is rendered here, once, from
 * the committed entity, and frozen on the stream entry, so every delivery attempt of the event
 * sends the same bytes. A tenant without a {@code webhook_url} gets nothing queued and the event
 * completes (counted as {@code no_target}, not as a failure).
 *
 * <p>Runs with the event's tenant bound (the relay does that). A repeated delivery of the outbox
 * event queues the same body again; consumers deduplicate on {@code data.transaction_id} + {@code
 * event} (CG-3).
 */
public class WebhookDispatcher implements OutboxDispatcher {

  private static final Logger log = LoggerFactory.getLogger(WebhookDispatcher.class);

  private final RedissonClient redisson;
  private final TenantService tenants;
  private final WebhookBodies bodies;
  private final MeterRegistry meters;

  public WebhookDispatcher(
      RedissonClient redisson, TenantService tenants, WebhookBodies bodies, MeterRegistry meters) {
    this.redisson = redisson;
    this.tenants = tenants;
    this.bodies = bodies;
    this.meters = meters;
  }

  @Override
  public OutboxEventType type() {
    return OutboxEventType.WEBHOOK;
  }

  @Override
  public void dispatch(OutboxEvent event) {
    String name = String.valueOf(event.payload().get("event"));
    if (tenants.webhookTarget(event.tenantId()).isEmpty()) {
      LedgerMetrics.counter(
              meters, WebhookStream.DELIVERY_METRIC, "outcome", WebhookStream.NO_TARGET)
          .increment();
      log.debug("webhook {} of tenant {}: no webhook_url, not sent", name, event.tenantId());
      return;
    }
    Map<String, String> fields = new LinkedHashMap<>();
    fields.put(WebhookStream.TENANT_ID, event.tenantId());
    fields.put(WebhookStream.EVENT, name);
    fields.put(WebhookStream.OUTBOX_ID, Long.toString(event.id()));
    fields.put(WebhookStream.ATTEMPT, "1");
    fields.put(WebhookStream.BODY, bodies.render(event.payload()));
    redisson
        .<String, String>getStream(RedisKeys.Global.webhookStream(), StringCodec.INSTANCE)
        .add(StreamAddArgs.entries(fields));
  }
}
