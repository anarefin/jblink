package com.jblink.ledger.queue.consumer;

import com.jblink.ledger.queue.lease.PartitionLeases;
import com.jblink.ledger.service.QueuedTransactionProcessor;
import com.jblink.ledger.service.metrics.LedgerMetrics;
import com.jblink.ledger.service.model.TaskOutcome;
import com.jblink.ledger.service.model.TransactionTask;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import io.micrometer.observation.transport.Kind;
import io.micrometer.observation.transport.ReceiverContext;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The single consumer of one partition (04 §3.3, §4; D-4), run on its own virtual thread while this
 * instance holds the partition's lease. One message at a time:
 *
 * <ol>
 *   <li><b>consume</b>: an idle pending entry ({@code XAUTOCLAIM}, a redelivery) if there is one,
 *       else the next new entry ({@code XREADGROUP}). After a takeover, new entries wait until the
 *       previous holder's pending ones are claimed, so they are not overtaken;
 *   <li><b>apply</b>: {@link QueuedTransactionProcessor#process} in a consume span that continues
 *       the task's {@code traceparent} (09 §2);
 *   <li><b>ack</b>: {@code XACK} only once the outcome is committed (applied, or already
 *       processed);
 *   <li><b>failure</b>: otherwise the {@link FailurePolicy} decides.
 * </ol>
 *
 * It stops when asked ({@link #stop()}: the message in progress is finished first), when the lease
 * is lost, or when Redis fails; the {@link PartitionWorker} then reaps it.
 */
public class PartitionConsumer implements Runnable {

  public static final String PROCESSING_METRIC = "ledger.queue.processing.duration";
  public static final String CONSUME_OBSERVATION = "ledger.queue.consume";

  /**
   * Timer (jledger 18, D-118.2): a queued transaction's end-to-end latency, from its acceptance
   * ({@code enqueued_at}) to the worker's apply, retries included. Its p99 has an SLO of 2 s.
   */
  public static final String END_TO_END_METRIC = "ledger.queue.end_to_end.duration";

  /** How long to wait for a previous holder's pending entries to become claimable. */
  static final Duration TAKEOVER_BACKOFF = Duration.ofMillis(200);

  /** Due retries handled between two main-stream messages at most. */
  static final int RETRIES_PER_TURN = 10;

  private static final Logger log = LoggerFactory.getLogger(PartitionConsumer.class);

  private final PartitionStream stream;
  private final PartitionLeases leases;
  private final QueuedTransactionProcessor processor;
  private final FailurePolicy failures;
  private final Duration visibilityTimeout;
  private final Duration pollTimeout;
  private final MeterRegistry meters;
  private final ObservationRegistry observations;
  private volatile boolean stopping;
  private boolean takeoverDone;
  private long nextClaimAt;

  public PartitionConsumer(
      PartitionStream stream,
      PartitionLeases leases,
      QueuedTransactionProcessor processor,
      FailurePolicy failures,
      Duration visibilityTimeout,
      Duration pollTimeout,
      MeterRegistry meters,
      ObservationRegistry observations) {
    this.stream = stream;
    this.leases = leases;
    this.processor = processor;
    this.failures = failures;
    this.visibilityTimeout = visibilityTimeout;
    this.pollTimeout = pollTimeout;
    this.meters = meters;
    this.observations = observations;
  }

  public int partition() {
    return stream.partition();
  }

  /** Asks the loop to stop after the message in progress, if any. */
  public void stop() {
    stopping = true;
  }

  @Override
  public void run() {
    try {
      stream.ensureGroup();
      while (!stopping && leases.isHeld(partition())) {
        next().ifPresent(this::handle);
        retries();
      }
    } catch (RuntimeException e) {
      log.warn("consumer of partition {} stopped: {}", partition(), e.toString());
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  /** The consume hook: a redelivery first, then a new entry. */
  Optional<PartitionMessage> next() throws InterruptedException {
    long now = System.nanoTime();
    if (!takeoverDone || now - nextClaimAt >= 0) {
      Optional<PartitionMessage> claimed = stream.claimIdle(visibilityTimeout);
      nextClaimAt = now + Math.min(visibilityTimeout.toNanos(), TimeUnit.SECONDS.toNanos(1));
      if (claimed.isPresent()) {
        return claimed;
      }
    }
    if (!takeoverDone) {
      if (stream.othersPending()) {
        Thread.sleep(TAKEOVER_BACKOFF);
        return Optional.empty();
      }
      takeoverDone = true;
    }
    if (stopping) {
      return Optional.empty();
    }
    return stream.readNew(pollTimeout);
  }

  /**
   * The retry hook (ADR 0002): between messages, up to {@link #RETRIES_PER_TURN} due retries the
   * failure policy parked for this partition.
   */
  void retries() {
    for (int i = 0;
        i < RETRIES_PER_TURN && !stopping && failures.handleDueRetry(partition());
        i++) {
      // each call handled one
    }
  }

  /** The apply, ack and failure hooks for one message. */
  void handle(PartitionMessage message) {
    long started = System.nanoTime();
    String result;
    TransactionTask task = null;
    try {
      task = TransactionTask.fromFields(message.fields());
      TaskOutcome outcome = apply(message, task);
      if (outcome.acknowledge()) {
        stream.acknowledge(message.id());
        result = outcome.kind().name().toLowerCase(java.util.Locale.ROOT);
        if (outcome.kind() == TaskOutcome.Kind.APPLIED) {
          recordEndToEnd(task);
        }
      } else {
        RuntimeException failure = outcome.failure();
        result = fail(message, task, failure == null ? new IllegalStateException() : failure);
      }
    } catch (IllegalArgumentException e) {
      result = fail(message, task, e);
    }
    LedgerMetrics.timer(
            meters, PROCESSING_METRIC, "partition", Integer.toString(partition()), "result", result)
        .record(System.nanoTime() - started, TimeUnit.NANOSECONDS);
  }

  private void recordEndToEnd(TransactionTask task) {
    Duration latency = Duration.between(task.enqueuedAt(), java.time.Instant.now());
    if (!latency.isNegative()) {
      LedgerMetrics.timer(meters, END_TO_END_METRIC).record(latency);
    }
  }

  private TaskOutcome apply(PartitionMessage message, TransactionTask task) {
    ReceiverContext<Map<String, String>> context =
        new ReceiverContext<>((carrier, key) -> carrier.get(key), Kind.CONSUMER);
    context.setCarrier(message.fields());
    context.setRemoteServiceName("redis");
    Observation observation =
        Observation.createNotStarted(CONSUME_OBSERVATION, () -> context, observations)
            .contextualName(
                "queue consume " + com.jblink.ledger.service.domain.Partitions.stream(partition()))
            .lowCardinalityKeyValue("partition", Integer.toString(partition()));
    return observation.observe(() -> processor.process(task));
  }

  private String fail(
      PartitionMessage message, @Nullable TransactionTask task, RuntimeException failure) {
    if (failures.onFailure(message, task, failure) == FailurePolicy.Disposition.ACKNOWLEDGE) {
      stream.acknowledge(message.id());
    }
    return "failed";
  }
}
