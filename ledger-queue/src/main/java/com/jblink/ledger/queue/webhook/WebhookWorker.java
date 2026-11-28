package com.jblink.ledger.queue.webhook;

import static com.jblink.ledger.queue.webhook.WebhookStream.ATTEMPT;
import static com.jblink.ledger.queue.webhook.WebhookStream.BODY;
import static com.jblink.ledger.queue.webhook.WebhookStream.EVENT;
import static com.jblink.ledger.queue.webhook.WebhookStream.TENANT_ID;

import com.jblink.ledger.common.util.RedisKeys;
import com.jblink.ledger.queue.consumer.DeadLetterQueue;
import com.jblink.ledger.queue.scheduler.DelayedQueue;
import com.jblink.ledger.queue.support.StreamConsumerPool;
import com.jblink.ledger.service.TenantService;
import com.jblink.ledger.service.WebhookTransport;
import com.jblink.ledger.service.config.WebhookProperties;
import com.jblink.ledger.service.metrics.LedgerMetrics;
import com.jblink.ledger.service.model.WebhookTarget;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.redisson.api.RedissonClient;
import org.redisson.api.stream.StreamAddArgs;
import org.redisson.api.stream.StreamMessageId;
import org.redisson.client.codec.StringCodec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;

/**
 * The consumers of the webhook delivery queue {@code ledger:q:webhook} (08 §1; {@code
 * ledger.queue.webhook-concurrency}, default 20), on virtual threads in the worker consumer group
 * ({@link StreamConsumerPool}). Each entry is POSTed to the webhook URL of the tenant it names,
 * with that tenant's headers and secret only (07 §3): the target is read per delivery from the
 * entry's {@code tenant_id}.
 *
 * <ul>
 *   <li>a 2xx answer completes it ({@code delivered});
 *   <li>a non-2xx answer or an I/O error schedules the same entry, attempt + 1, on the backoff ZSET
 *       {@code ledger:q:webhook-delayed} (1 s doubling, capped at 1 h; {@code ledger.webhook.*}),
 *       whose mover adds it back to the stream when due ({@code retried});
 *   <li>the {@code max-attempts}-th failure moves it to {@code ledger:q:webhook:dlq} and counts
 *       {@code ledger.webhook.failed} ({@code dead_lettered});
 *   <li>a tenant that has no {@code webhook_url} any more completes it without a call ({@code
 *       no_target}); an unreadable entry is dead-lettered ({@code malformed}).
 * </ul>
 *
 * Every outcome counts {@code ledger.webhook.delivery.total{outcome}}. Logs carry the tenant id,
 * event name and outcome only: never the body, URL, headers or secret (09 §2); a failure is stored
 * as the exception's class name. If reading the target fails (the admin database is down) the entry
 * is left pending and claimed again with {@code XAUTOCLAIM} after the visibility timeout.
 */
public class WebhookWorker extends StreamConsumerPool {

  private static final Logger log = LoggerFactory.getLogger(WebhookWorker.class);

  private final RedissonClient redisson;
  private final TenantService tenants;
  private final ObjectProvider<WebhookTransport> transports;
  private final DelayedQueue delayed;
  private final WebhookProperties properties;
  private final Clock clock;
  private final MeterRegistry meters;
  private @Nullable WebhookTransport transport;

  public WebhookWorker(
      RedissonClient redisson,
      TenantService tenants,
      ObjectProvider<WebhookTransport> transports,
      DelayedQueue delayed,
      WebhookProperties properties,
      String group,
      String instanceId,
      int workers,
      Duration visibilityTimeout,
      Duration pollTimeout,
      Duration shutdownTimeout,
      Clock clock,
      MeterRegistry meters) {
    super(
        redisson,
        RedisKeys.Global.webhookStream(),
        new Settings(
            "webhook",
            group,
            instanceId,
            workers,
            1,
            visibilityTimeout,
            pollTimeout,
            shutdownTimeout,
            false));
    this.redisson = redisson;
    this.tenants = tenants;
    this.transports = transports;
    this.delayed = delayed;
    this.properties = properties;
    this.clock = clock;
    this.meters = meters;
  }

  @Override
  protected boolean prepare() {
    WebhookTransport found = transports.getIfAvailable();
    if (found == null) {
      log.warn("no webhook transport is configured; webhook deliveries stay queued");
      return false;
    }
    transport = found;
    return true;
  }

  @Override
  protected void handle(Map<StreamMessageId, Map<String, String>> entries) {
    entries.forEach(this::handle);
  }

  /** Delivers one entry and acknowledges it, unless its target could not be read. */
  void handle(StreamMessageId id, Map<String, String> fields) {
    String tenant = fields.get(TENANT_ID);
    String event = fields.get(EVENT);
    String body = fields.get(BODY);
    int attempt = attempt(fields.get(ATTEMPT));
    if (tenant == null || event == null || body == null || attempt < 1) {
      deadLetter(fields, "malformed webhook entry");
      acknowledge(id);
      outcome(WebhookStream.MALFORMED, String.valueOf(tenant), String.valueOf(event), attempt);
      return;
    }
    Optional<WebhookTarget> target = tenants.webhookTarget(tenant);
    if (target.isEmpty()) {
      acknowledge(id);
      outcome(WebhookStream.NO_TARGET, tenant, event, attempt);
      return;
    }
    String failure = send(target.get(), body);
    if (failure == null) {
      acknowledge(id);
      outcome(WebhookStream.DELIVERED, tenant, event, attempt);
      return;
    }
    if (attempt >= properties.maxAttempts()) {
      deadLetter(fields, failure);
      LedgerMetrics.counter(meters, WebhookStream.FAILED_METRIC).increment();
      acknowledge(id);
      outcome(WebhookStream.DEAD_LETTERED, tenant, event, attempt);
      return;
    }
    Map<String, String> next = new LinkedHashMap<>(fields);
    next.put(ATTEMPT, Integer.toString(attempt + 1));
    delayed.schedule(
        RedisKeys.Global.webhookStream(), next, clock.instant().plus(properties.backoff(attempt)));
    acknowledge(id);
    outcome(WebhookStream.RETRIED, tenant, event, attempt);
  }

  /** {@code null} when the target answered 2xx, else why the attempt failed (no payload data). */
  private @Nullable String send(WebhookTarget target, String body) {
    WebhookTransport t = transport;
    if (t == null) {
      throw new IllegalStateException("the webhook worker is not started");
    }
    try {
      int status = t.post(target, body);
      return status >= 200 && status < 300 ? null : "HTTP " + status;
    } catch (RuntimeException e) {
      return e.getClass().getSimpleName();
    }
  }

  private void outcome(String outcome, String tenant, String event, int attempt) {
    LedgerMetrics.counter(meters, WebhookStream.DELIVERY_METRIC, "outcome", outcome).increment();
    if (outcome.equals(WebhookStream.DELIVERED) || outcome.equals(WebhookStream.NO_TARGET)) {
      log.debug(
          "webhook tenant={} event={} outcome={} attempt={}", tenant, event, outcome, attempt);
    } else {
      log.warn("webhook tenant={} event={} outcome={} attempt={}", tenant, event, outcome, attempt);
    }
  }

  private void deadLetter(Map<String, String> fields, String error) {
    Map<String, String> entry = new LinkedHashMap<>(fields);
    entry.put(WebhookStream.ERROR, error);
    entry.put(DeadLetterQueue.AT, clock.instant().toString());
    redisson
        .<String, String>getStream(RedisKeys.Global.webhookDeadLetters(), StringCodec.INSTANCE)
        .add(StreamAddArgs.entries(entry));
  }

  private static int attempt(@Nullable String value) {
    if (value == null) {
      return 0;
    }
    try {
      return Integer.parseInt(value);
    } catch (NumberFormatException e) {
      return 0;
    }
  }
}
