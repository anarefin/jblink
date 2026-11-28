package com.jblink.ledger.queue.consumer;

import static com.jblink.ledger.queue.producer.WebhookStream.ATTEMPT;
import static com.jblink.ledger.queue.producer.WebhookStream.BODY;
import static com.jblink.ledger.queue.producer.WebhookStream.EVENT;
import static com.jblink.ledger.queue.producer.WebhookStream.TENANT_ID;

import com.jblink.ledger.queue.producer.WebhookStream;
import com.jblink.ledger.queue.scheduler.DelayedQueue;
import com.jblink.ledger.service.TenantService;
import com.jblink.ledger.service.WebhookTransport;
import com.jblink.ledger.service.config.WebhookProperties;
import com.jblink.ledger.service.metrics.LedgerMetrics;
import com.jblink.ledger.service.model.WebhookTarget;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import org.jspecify.annotations.Nullable;
import org.redisson.api.RStream;
import org.redisson.api.RedissonClient;
import org.redisson.api.stream.AutoClaimResult;
import org.redisson.api.stream.StreamAddArgs;
import org.redisson.api.stream.StreamCreateGroupArgs;
import org.redisson.api.stream.StreamMessageId;
import org.redisson.api.stream.StreamReadGroupArgs;
import org.redisson.client.RedisException;
import org.redisson.client.codec.StringCodec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.SmartLifecycle;

/**
 * The consumers of the webhook delivery queue {@code ledger:q:webhook} (08 §1; {@code
 * ledger.queue.webhook-concurrency}, default 20), on virtual threads in the worker consumer group.
 * Each entry is POSTed to the webhook URL of the tenant it names, with that tenant's headers and
 * secret only (07 §3): the target is read per delivery from the entry's {@code tenant_id}.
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
 * event name and outcome only: never the body, URL, headers or secret (09 §2). If reading the
 * target fails (the admin database is down) the entry is left pending and claimed again with {@code
 * XAUTOCLAIM} after the visibility timeout.
 */
public class WebhookWorker implements SmartLifecycle {

  private static final Logger log = LoggerFactory.getLogger(WebhookWorker.class);

  private final RStream<String, String> stream;
  private final RedissonClient redisson;
  private final TenantService tenants;
  private final ObjectProvider<WebhookTransport> transports;
  private final DelayedQueue delayed;
  private final WebhookProperties properties;
  private final String group;
  private final String instanceId;
  private final int workers;
  private final Duration visibilityTimeout;
  private final Duration pollTimeout;
  private final Duration shutdownTimeout;
  private final Clock clock;
  private final MeterRegistry meters;
  private final List<Thread> threads = new ArrayList<>();
  private volatile boolean running;
  private volatile boolean groupReady;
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
    this.redisson = redisson;
    this.stream = redisson.getStream(WebhookStream.STREAM, StringCodec.INSTANCE);
    this.tenants = tenants;
    this.transports = transports;
    this.delayed = delayed;
    this.properties = properties;
    this.group = group;
    this.instanceId = instanceId;
    this.workers = workers;
    this.visibilityTimeout = visibilityTimeout;
    this.pollTimeout = pollTimeout;
    this.shutdownTimeout = shutdownTimeout;
    this.clock = clock;
    this.meters = meters;
  }

  @Override
  public synchronized void start() {
    if (running) {
      return;
    }
    WebhookTransport found = transports.getIfAvailable();
    if (found == null) {
      log.warn("no webhook transport is configured; webhook deliveries stay queued");
      return;
    }
    transport = found;
    running = true;
    for (int i = 0; i < workers; i++) {
      String consumer = instanceId + "-webhook-" + i;
      threads.add(Thread.ofVirtual().name("webhook-consumer-" + i).start(() -> loop(consumer)));
    }
    log.info("webhook worker started with {} consumers", workers);
  }

  @Override
  public void stop() {
    List<Thread> stopping;
    synchronized (this) {
      running = false;
      stopping = new ArrayList<>(threads);
      threads.clear();
    }
    long deadline = System.nanoTime() + shutdownTimeout.toNanos();
    for (Thread t : stopping) {
      long wait = deadline - System.nanoTime();
      if (wait > 0) {
        try {
          t.join(Duration.ofNanos(wait));
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
          return;
        }
      }
    }
  }

  @Override
  public boolean isRunning() {
    return running;
  }

  private void loop(String consumer) {
    long nextClaim = 0;
    while (running) {
      try {
        ensureGroup();
        Map.Entry<StreamMessageId, Map<String, String>> entry = null;
        if (System.nanoTime() - nextClaim >= 0) {
          entry = claimIdle(consumer);
          nextClaim = System.nanoTime() + TimeUnit.SECONDS.toNanos(1);
        }
        if (entry == null && running) {
          entry = readNew(consumer);
        }
        if (entry != null) {
          handle(entry.getKey(), entry.getValue());
        }
      } catch (RuntimeException e) {
        log.warn("webhook consumer {} failed: {}", consumer, e.getClass().getSimpleName());
        if (String.valueOf(e.getMessage()).contains("NOGROUP")) {
          groupReady = false; // Redis lost the stream (flush, restart): create the group again
        }
        sleep();
      }
    }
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
    delayed.schedule(WebhookStream.STREAM, next, clock.instant().plus(properties.backoff(attempt)));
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
        .<String, String>getStream(WebhookStream.DEAD_LETTERS, StringCodec.INSTANCE)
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

  private void ensureGroup() {
    if (groupReady) {
      return;
    }
    try {
      stream.createGroup(StreamCreateGroupArgs.name(group).id(StreamMessageId.ALL).makeStream());
    } catch (RedisException e) {
      if (e.getMessage() == null || !e.getMessage().contains("BUSYGROUP")) {
        throw e;
      }
    }
    groupReady = true;
  }

  private Map.@Nullable Entry<StreamMessageId, Map<String, String>> claimIdle(String consumer) {
    AutoClaimResult<String, String> result =
        stream.autoClaim(
            group,
            consumer,
            visibilityTimeout.toMillis(),
            TimeUnit.MILLISECONDS,
            StreamMessageId.MIN,
            1);
    Map<StreamMessageId, Map<String, String>> messages = result.getMessages();
    if (messages == null || messages.isEmpty()) {
      return null;
    }
    return messages.entrySet().iterator().next();
  }

  private Map.@Nullable Entry<StreamMessageId, Map<String, String>> readNew(String consumer) {
    Map<StreamMessageId, Map<String, String>> read =
        stream.readGroup(
            group, consumer, StreamReadGroupArgs.neverDelivered().count(1).timeout(pollTimeout));
    if (read == null || read.isEmpty()) {
      return null;
    }
    return read.entrySet().iterator().next();
  }

  private void acknowledge(StreamMessageId id) {
    stream.ack(group, id);
    stream.remove(id);
  }

  private static void sleep() {
    try {
      Thread.sleep(500);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }
}
