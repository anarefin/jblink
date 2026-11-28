package com.jblink.ledger.queue.hook;

import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.queue.config.HookQueueProperties;
import com.jblink.ledger.queue.scheduler.DelayedQueue;
import com.jblink.ledger.service.HookService;
import com.jblink.ledger.service.HookTransport;
import com.jblink.ledger.service.TenantService;
import com.jblink.ledger.service.domain.HookRules;
import com.jblink.ledger.service.metrics.LedgerMetrics;
import com.jblink.ledger.service.model.Hook;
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
 * The consumers of the hook call queue {@code ledger:q:hook} (08 §2; {@code
 * ledger.hooks.concurrency}, default 10), on virtual threads in the worker consumer group. For each
 * entry the hook is re-read in the entry's tenant (07 §3), so a hook deleted or deactivated since
 * it was queued is never called ({@code skipped}). The call is a signed POST with {@code X-Hook-ID}
 * and {@code X-Hook-Type} within the hook's own {@code timeout}; every attempt then records {@code
 * last_run}, and {@code last_success} when it succeeded. A failed attempt is retried through {@code
 * ledger:q:hook-delayed} with backoff while attempts ≤ {@code retry_count}, so a hook is called at
 * most {@code retry_count + 1} times per transaction; then it is dropped ({@code failed}).
 *
 * <p>Outcomes count {@code ledger.hook.calls.total{type, outcome}}. Logs carry tenant, hook id,
 * type and outcome only: never the URL, body or secret (09 §2). If the database cannot be read the
 * entry is left pending and claimed again after the visibility timeout.
 */
public class HookWorker implements SmartLifecycle {

  private static final Logger log = LoggerFactory.getLogger(HookWorker.class);

  private final RStream<String, String> stream;
  private final HookService hooks;
  private final TenantService tenants;
  private final ObjectProvider<HookTransport> transports;
  private final DelayedQueue delayed;
  private final HookQueueProperties properties;
  private final String group;
  private final String instanceId;
  private final Duration visibilityTimeout;
  private final Duration pollTimeout;
  private final Duration shutdownTimeout;
  private final Clock clock;
  private final MeterRegistry meters;
  private final List<Thread> threads = new ArrayList<>();
  private volatile boolean running;
  private volatile boolean groupReady;
  private @Nullable HookTransport transport;

  public HookWorker(
      RedissonClient redisson,
      HookService hooks,
      TenantService tenants,
      ObjectProvider<HookTransport> transports,
      DelayedQueue delayed,
      HookQueueProperties properties,
      String group,
      String instanceId,
      Duration visibilityTimeout,
      Duration pollTimeout,
      Duration shutdownTimeout,
      Clock clock,
      MeterRegistry meters) {
    this.stream = redisson.getStream(HookStream.STREAM, StringCodec.INSTANCE);
    this.hooks = hooks;
    this.tenants = tenants;
    this.transports = transports;
    this.delayed = delayed;
    this.properties = properties;
    this.group = group;
    this.instanceId = instanceId;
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
    HookTransport found = transports.getIfAvailable();
    if (found == null) {
      log.warn("no hook transport is configured; hook calls stay queued");
      return;
    }
    transport = found;
    running = true;
    for (int i = 0; i < properties.concurrency(); i++) {
      String consumer = instanceId + "-hook-" + i;
      threads.add(Thread.ofVirtual().name("hook-consumer-" + i).start(() -> loop(consumer)));
    }
    log.info("hook worker started with {} consumers", properties.concurrency());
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
        log.warn("hook consumer {} failed: {}", consumer, e.getClass().getSimpleName());
        if (String.valueOf(e.getMessage()).contains("NOGROUP")) {
          groupReady = false;
        }
        sleep();
      }
    }
  }

  /** Makes one attempt of the entry's call and acknowledges it. */
  void handle(StreamMessageId id, Map<String, String> fields) {
    String tenant = fields.get(HookStream.TENANT_ID);
    String hookId = fields.get(HookStream.HOOK_ID);
    String type = fields.get(HookStream.HOOK_TYPE);
    String body = fields.get(HookStream.BODY);
    int attempt = attempt(fields.get(HookStream.ATTEMPT));
    if (tenant == null
        || tenant.isBlank()
        || hookId == null
        || type == null
        || body == null
        || attempt < 1) {
      acknowledge(id);
      outcome(HookStream.MALFORMED, String.valueOf(tenant), String.valueOf(hookId), "unknown");
      return;
    }
    Optional<Hook> found = TenantContext.callAs(tenant, () -> hooks.find(hookId));
    if (found.isEmpty() || !found.get().active()) {
      acknowledge(id);
      outcome(HookStream.SKIPPED, tenant, hookId, type);
      return;
    }
    Hook hook = found.get();
    String secret = tenants.signingSecret(tenant).orElse(null);
    boolean success = call(hook, body, secret);
    TenantContext.callAs(
        tenant,
        () -> {
          hooks.recordRun(hookId, success);
          return null;
        });
    if (success) {
      acknowledge(id);
      outcome(HookStream.SUCCEEDED, tenant, hookId, type);
      return;
    }
    if (attempt <= hook.retryCount()) {
      Map<String, String> next = new LinkedHashMap<>(fields);
      next.put(HookStream.ATTEMPT, Integer.toString(attempt + 1));
      delayed.schedule(HookStream.STREAM, next, clock.instant().plus(properties.backoff(attempt)));
      acknowledge(id);
      outcome(HookStream.RETRIED, tenant, hookId, type);
      return;
    }
    acknowledge(id);
    outcome(HookStream.FAILED, tenant, hookId, type);
  }

  private boolean call(Hook hook, String body, @Nullable String secret) {
    HookTransport t = transport;
    if (t == null) {
      throw new IllegalStateException("the hook worker is not started");
    }
    Map<String, String> headers = new LinkedHashMap<>();
    headers.put(HookStream.HOOK_ID_HEADER, hook.hookId());
    headers.put(HookStream.HOOK_TYPE_HEADER, hook.type().name());
    try {
      return t.call(
              hook.url(), body, secret, headers, callTimeout(hook.timeout(), visibilityTimeout))
          .success();
    } catch (RuntimeException e) {
      return false;
    }
  }

  /**
   * The timeout of one call: the hook's own, clamped to 1–{@value HookRules#MAX_TIMEOUT_SECONDS} s
   * and to whole seconds below 90 % of the stream's visibility timeout, so an entry is never
   * claimed by another consumer while its call is still in flight.
   */
  static Duration callTimeout(int hookSeconds, Duration visibilityTimeout) {
    long belowVisibility = visibilityTimeout.multipliedBy(9).dividedBy(10).toSeconds();
    long seconds = Math.min(HookRules.effectiveTimeoutSeconds(hookSeconds), belowVisibility);
    return Duration.ofSeconds(Math.max(1, seconds));
  }

  private void outcome(String outcome, String tenant, String hookId, String type) {
    LedgerMetrics.counter(meters, HookStream.CALLS_METRIC, "type", type, "outcome", outcome)
        .increment();
    if (outcome.equals(HookStream.SUCCEEDED) || outcome.equals(HookStream.SKIPPED)) {
      log.debug("hook tenant={} hook={} type={} outcome={}", tenant, hookId, type, outcome);
    } else {
      log.warn("hook tenant={} hook={} type={} outcome={}", tenant, hookId, type, outcome);
    }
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
