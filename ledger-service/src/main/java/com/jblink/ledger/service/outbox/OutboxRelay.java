package com.jblink.ledger.service.outbox;

import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.service.OutboxService;
import com.jblink.ledger.service.config.OutboxProperties;
import com.jblink.ledger.service.metrics.LedgerMetrics;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Metrics;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * Delivers committed outbox events (04 §3.2, §8; D-2): right after commit for the events a request
 * just wrote ({@link #deliver(Collection)}), and on every poll for anything still due ({@link
 * #relayOnce()}), which covers a failed fast path and a process that died after commit.
 *
 * <p>Each event goes to the {@link OutboxDispatcher} registered for its type, inside its own trace
 * span and with its tenant bound. Within a batch, events of one {@code (tenant_id, aggregate)} are
 * dispatched in {@code id} order; once one of them fails the rest of that aggregate is handed back
 * for the next poll, so they never overtake it. A failure counts an attempt and backs off; the
 * {@code max_attempts}-th failure parks the event as {@code failed}, counts {@value #FAILED_METRIC}
 * and logs an error for alerting. An {@link OutboxDeferral} (the event must wait, nothing failed)
 * makes it due again after the first backoff step without counting an attempt, until the event is
 * older than {@code ledger.outbox.max-deferral}; then it is parked like a final failure.
 */
@Component
public class OutboxRelay {

  public static final String PENDING_METRIC = "ledger.outbox.pending";
  public static final String FAILED_METRIC = "ledger.outbox.failed.total";
  public static final String LAG_METRIC = "ledger.outbox.lag";
  public static final String DISPATCH_OBSERVATION = "ledger.outbox.dispatch";
  static final int PURGE_CHUNK = 1000;
  static final int MAX_ERROR_LENGTH = 500;

  private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);

  private final OutboxService outbox;
  private final Map<OutboxEventType, OutboxDispatcher> dispatchers;
  private final OutboxProperties properties;
  private final Clock clock;
  private final MeterRegistry meters;
  private final ObservationRegistry observations;
  private final Map<OutboxEventType, AtomicLong> undelivered = new EnumMap<>(OutboxEventType.class);

  public OutboxRelay(
      OutboxService outbox,
      List<OutboxDispatcher> dispatchers,
      OutboxProperties properties,
      Clock clock,
      ObjectProvider<MeterRegistry> meters,
      ObjectProvider<ObservationRegistry> observations) {
    this.outbox = outbox;
    this.dispatchers = byType(dispatchers);
    this.properties = properties;
    this.clock = clock;
    this.meters = meters.getIfAvailable(() -> Metrics.globalRegistry);
    this.observations = observations.getIfAvailable(() -> ObservationRegistry.NOOP);
    for (OutboxEventType type : OutboxEventType.values()) {
      AtomicLong count = new AtomicLong();
      undelivered.put(type, count);
      Gauge.builder(PENDING_METRIC, count, AtomicLong::get)
          .tag("event_type", type.name())
          .description("outbox events not yet delivered")
          .register(this.meters);
    }
  }

  /** The event types some dispatcher delivers; others stay in the table untouched. */
  public Set<OutboxEventType> deliverableTypes() {
    return Collections.unmodifiableSet(dispatchers.keySet());
  }

  /** One relay poll: claims a batch of due events and delivers it. Returns the number delivered. */
  public int relayOnce() {
    if (dispatchers.isEmpty()) {
      return 0;
    }
    int delivered =
        deliverClaimed(
            outbox.claimDue(dispatchers.keySet(), properties.batchSize(), properties.lease()));
    refreshUndelivered();
    return delivered;
  }

  /**
   * The after-commit fast path: delivers those of {@code ids} that no relay has claimed yet.
   * Returns the number delivered; anything not delivered is left to the relay.
   */
  public int deliver(Collection<Long> ids) {
    if (dispatchers.isEmpty() || ids.isEmpty()) {
      return 0;
    }
    return deliverClaimed(outbox.claim(ids, dispatchers.keySet(), properties.lease()));
  }

  /** Deletes completed events older than {@code ledger.outbox.retention}; returns how many. */
  public int purge() {
    int total = 0;
    int deleted;
    do {
      deleted = outbox.purgeCompleted(properties.retention(), PURGE_CHUNK);
      total += deleted;
    } while (deleted == PURGE_CHUNK);
    return total;
  }

  /** Re-reads the {@value #PENDING_METRIC} gauges. */
  public void refreshUndelivered() {
    Map<OutboxEventType, Long> counts = outbox.undelivered();
    undelivered.forEach((type, gauge) -> gauge.set(counts.getOrDefault(type, 0L)));
  }

  private int deliverClaimed(List<OutboxEvent> claimed) {
    Map<List<String>, List<OutboxEvent>> byAggregate = new LinkedHashMap<>();
    for (OutboxEvent e : claimed) {
      byAggregate
          .computeIfAbsent(
              List.of(e.tenantId(), e.aggregateType(), e.aggregateId()), k -> new ArrayList<>())
          .add(e);
    }
    int delivered = 0;
    for (List<OutboxEvent> events : byAggregate.values()) {
      for (int i = 0; i < events.size(); i++) {
        if (dispatch(events.get(i))) {
          delivered++;
        } else {
          outbox.release(
              events.subList(i + 1, events.size()).stream().map(OutboxEvent::id).toList());
          break;
        }
      }
    }
    return delivered;
  }

  private boolean dispatch(OutboxEvent event) {
    OutboxDispatcher dispatcher = dispatchers.get(event.type());
    try {
      if (dispatcher == null) {
        throw new IllegalStateException("no dispatcher for " + event.type());
      }
      Observation.createNotStarted(DISPATCH_OBSERVATION, observations)
          .contextualName("outbox dispatch " + event.type())
          .lowCardinalityKeyValue("event_type", event.type().name())
          .observeChecked(() ->
              TenantContext.callAs(
                  event.tenantId(),
                  () -> {
                    dispatcher.dispatch(event);
                    return null;
                  }));
    } catch (OutboxDeferral e) {
      if (lag(event).compareTo(properties.maxDeferral()) >= 0) {
        park(event, "deferred longer than " + properties.maxDeferral() + ": " + describe(e));
      } else {
        outbox.defer(event.id(), describe(e), properties.backoff(1));
        log.debug("outbox event {} ({}) deferred: {}", event.id(), event.type(), e.getMessage());
      }
      return false;
    } catch (Exception e) {
      recordFailure(event, e);
      return false;
    }
    outbox.completed(event.id());
    LedgerMetrics.timer(meters, LAG_METRIC, "event_type", event.type().name()).record(lag(event));
    return true;
  }

  private void recordFailure(OutboxEvent event, Exception cause) {
    int attempt = event.attempts() + 1;
    String error = describe(cause);
    if (attempt >= event.maxAttempts()) {
      park(event, error);
    } else {
      Duration backoff = properties.backoff(attempt);
      outbox.retryLater(event.id(), error, backoff);
      log.warn(
          "outbox event {} ({}) attempt {} failed, retrying in {}: {}",
          event.id(),
          event.type(),
          attempt,
          backoff,
          error);
    }
  }

  /** Parks {@code event} as {@code failed}, counts {@value #FAILED_METRIC} and logs an error. */
  private void park(OutboxEvent event, String error) {
    outbox.failed(event.id(), error);
    LedgerMetrics.counter(meters, FAILED_METRIC, "event_type", event.type().name()).increment();
    log.error(
        "outbox event {} ({}) of tenant {} failed after {} attempts and will not be retried: {}",
        event.id(),
        event.type(),
        event.tenantId(),
        event.attempts() + 1,
        error);
  }

  private Duration lag(OutboxEvent event) {
    Duration lag = Duration.between(event.createdAt(), clock.instant());
    return lag.isNegative() ? Duration.ZERO : lag;
  }

  /** The exception class and message, bounded; payloads are never included. */
  static String describe(Throwable e) {
    String message = e.getMessage();
    String text = e.getClass().getSimpleName() + (message == null ? "" : ": " + message);
    return text.length() <= MAX_ERROR_LENGTH ? text : text.substring(0, MAX_ERROR_LENGTH);
  }

  private static Map<OutboxEventType, OutboxDispatcher> byType(List<OutboxDispatcher> all) {
    Map<OutboxEventType, OutboxDispatcher> result = new EnumMap<>(OutboxEventType.class);
    for (OutboxDispatcher d : all) {
      if (result.putIfAbsent(d.type(), d) != null) {
        throw new IllegalStateException("two outbox dispatchers for " + d.type());
      }
    }
    return result;
  }
}
