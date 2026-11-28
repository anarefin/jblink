package com.jblink.ledger.queue.consumer;

import com.jblink.ledger.common.exception.LedgerException;
import com.jblink.ledger.queue.config.QueueRetryProperties;
import com.jblink.ledger.queue.scheduler.DelayedQueue;
import com.jblink.ledger.service.QueuedTransactionProcessor;
import com.jblink.ledger.service.QueuedTransactionRejecter;
import com.jblink.ledger.service.domain.Partitions;
import com.jblink.ledger.service.metrics.LedgerMetrics;
import com.jblink.ledger.service.model.RejectionOutcome;
import com.jblink.ledger.service.model.TaskOutcome;
import com.jblink.ledger.service.model.TransactionTask;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.jspecify.annotations.Nullable;
import org.redisson.api.RedissonClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Ticket 15's failure policy (04 §3.4, §4; ADR 0002): every failed message gets a definite outcome
 * instead of looping.
 *
 * <ul>
 *   <li>{@link FailureClassifier} decides retry or reject from the error and the tries so far;
 *   <li><b>reject</b>: {@link QueuedTransactionRejecter} writes the REJECTED queue copy and its
 *       {@code transaction.rejected} event, balances unchanged;
 *   <li><b>retry</b>: at most {@code partition-retry-inline-max} times in place with a short,
 *       doubling backoff, then parked in the retry delay ZSET for an exponential backoff with
 *       jitter, from which ticket 18's mover adds it to the partition's {@link RetryStream} once
 *       due; the main-stream message is then acknowledged, so later messages of the partition
 *       proceed. The lease holder handles due retries between messages ({@link #handleDueRetry}); a
 *       retry that fails again is parked with the next backoff;
 *   <li><b>dead letter</b> ({@link DeadLetterQueue}): an unreadable entry, a task with no queued
 *       parent, and a rejection whose write still fails at the max attempts.
 * </ul>
 *
 * Nothing is dropped: a message is acknowledged only once its outcome or its next home (retry ZSET,
 * dead-letter stream) is written; a Redis failure is thrown, and the message stays pending for
 * redelivery. Logs carry ids and reason tags only.
 */
public class RetryRejectPolicy implements FailurePolicy {

  public static final String RETRIES_METRIC = "ledger.worker.retries.total";

  /** Retry reason when the rejection itself could not be written. */
  static final String REJECT_FAILED = "reject_failed";

  private static final Logger log = LoggerFactory.getLogger(RetryRejectPolicy.class);

  private final RedissonClient redisson;
  private final QueuedTransactionProcessor processor;
  private final QueuedTransactionRejecter rejecter;
  private final DeadLetterQueue deadLetters;
  private final DelayedQueue retryDelays;
  private final TenantQueueSettings tenantSettings;
  private final LockContentionListener contention;
  private final QueueRetryProperties settings;
  private final FailureClassifier classifier;
  private final RetryBackoff backoff;
  private final Clock clock;
  private final MeterRegistry meters;
  private final Map<Integer, RetryStream> retryStreams = new ConcurrentHashMap<>();
  private final Map<Integer, Long> nextScan = new ConcurrentHashMap<>();

  public RetryRejectPolicy(
      RedissonClient redisson,
      QueuedTransactionProcessor processor,
      QueuedTransactionRejecter rejecter,
      DeadLetterQueue deadLetters,
      DelayedQueue retryDelays,
      TenantQueueSettings tenantSettings,
      LockContentionListener contention,
      QueueRetryProperties settings,
      Clock clock,
      MeterRegistry meters) {
    this.redisson = redisson;
    this.processor = processor;
    this.rejecter = rejecter;
    this.deadLetters = deadLetters;
    this.retryDelays = retryDelays;
    this.tenantSettings = tenantSettings;
    this.contention = contention;
    this.settings = settings;
    this.classifier =
        new FailureClassifier(
            settings.maxRetryAttempts(), settings.rejectLockContentionImmediately());
    this.backoff = new RetryBackoff(settings.retryBaseDelay(), settings.retryMaxDelay());
    this.clock = clock;
    this.meters = meters;
  }

  @Override
  public Disposition onFailure(
      PartitionMessage message, @Nullable TransactionTask task, RuntimeException failure) {
    String source = Partitions.stream(message.partition());
    if (task == null) {
      deadLetter(message.partition(), source, message.fields(), null, describe(failure));
      return Disposition.ACKNOWLEDGE;
    }
    settle(
        message.partition(),
        source,
        message.fields(),
        task,
        failure,
        settings.partitionRetryInlineMax());
    return Disposition.ACKNOWLEDGE;
  }

  @Override
  public boolean handleDueRetry(int partition) {
    long now = System.nanoTime();
    Long next = nextScan.get(partition);
    if (next != null && now - next < 0) {
      return false;
    }
    RetryStream retries = retryStream(partition);
    var due = retries.next();
    if (due.isEmpty()) {
      nextScan.put(partition, now + settings.retryPollInterval().toNanos());
      return false;
    }
    RetryStream.Entry entry = due.get();
    TransactionTask task;
    try {
      task = TransactionTask.fromFields(entry.fields());
    } catch (IllegalArgumentException e) {
      deadLetter(partition, RetryStream.name(partition), entry.fields(), null, describe(e));
      retries.remove(entry.id());
      return true;
    }
    TaskOutcome outcome = processor.process(task);
    if (!outcome.acknowledge()) {
      RuntimeException failure = outcome.failure();
      settle(
          partition,
          RetryStream.name(partition),
          entry.fields(),
          task,
          failure == null ? new IllegalStateException("failed") : failure,
          0);
    }
    retries.remove(entry.id());
    return true;
  }

  /**
   * Gives {@code task}, whose try {@code task.attempt() + 1} failed with {@code failure}, its next
   * step: rejected, retried in place (up to {@code inlineBudget} times), parked on the retry
   * stream, or dead-lettered.
   */
  private void settle(
      int partition,
      String source,
      Map<String, String> fields,
      TransactionTask task,
      RuntimeException failure,
      int inlineBudget) {
    int retryCount = task.attempt();
    int inline = 0;
    RuntimeException current = failure;
    while (true) {
      if (FailureClassifier.isLockContention(current)) {
        notifyContention(task);
      }
      FailureClassifier.Decision decision =
          classifier.decide(
              current, retryCount, tenantSettings.insufficientFundRetries(task.tenantId()));
      String retryReason = decision.reason();
      if (decision.action() == FailureClassifier.Action.REJECT) {
        RuntimeException writeFailure =
            reject(partition, source, fields, task, current, decision, retryCount);
        if (writeFailure == null) {
          return;
        }
        if (FailureClassifier.hasReachedMaxRetryAttempt(settings.maxRetryAttempts(), retryCount)) {
          deadLetter(
              partition, source, fields, task, "rejection failed: " + describe(writeFailure));
          return;
        }
        retryReason = REJECT_FAILED;
      }
      LedgerMetrics.counter(meters, RETRIES_METRIC, "reason", retryReason).increment();
      retryCount++;
      TransactionTask next = withAttempt(task, retryCount);
      if (inline < inlineBudget && pause(inline)) {
        inline++;
        TaskOutcome outcome = processor.process(next);
        if (outcome.acknowledge()) {
          return;
        }
        RuntimeException again = outcome.failure();
        current = again == null ? new IllegalStateException("failed") : again;
        continue;
      }
      Duration delay = backoff.delay(retryCount);
      retryStream(partition).park(retryDelays, next, clock.instant().plus(delay), retryReason);
      log.info(
          "queued transaction task {} on partition {} parked for retry {} in {} ms ({})",
          task.transactionId(),
          partition,
          retryCount,
          delay.toMillis(),
          retryReason);
      return;
    }
  }

  /** Writes the rejection; returns {@code null} when it is settled, else why the write failed. */
  private @Nullable RuntimeException reject(
      int partition,
      String source,
      Map<String, String> fields,
      TransactionTask task,
      RuntimeException failure,
      FailureClassifier.Decision decision,
      int retryCount) {
    RejectionOutcome outcome;
    try {
      outcome =
          rejecter.reject(
              task, FailureClassifier.rejectionMessage(failure, retryCount), decision.reason());
    } catch (RuntimeException e) {
      log.warn(
          "rejecting queued transaction task {} failed: {}",
          task.transactionId(),
          e.getClass().getSimpleName());
      return e;
    }
    if (outcome.kind() == RejectionOutcome.Kind.NOT_REJECTABLE) {
      deadLetter(partition, source, fields, task, "no queued parent: " + describe(failure));
    } else {
      log.info(
          "queued transaction task {} on partition {} {} ({})",
          task.transactionId(),
          partition,
          outcome.kind() == RejectionOutcome.Kind.REJECTED ? "rejected" : "already processed",
          decision.reason());
    }
    return null;
  }

  private void deadLetter(
      int partition,
      String source,
      Map<String, String> fields,
      @Nullable TransactionTask task,
      String error) {
    deadLetters.add(partition, source, fields, error);
    log.warn(
        "message {} from {} dead-lettered: {}",
        task == null ? "(unreadable)" : task.transactionId(),
        source,
        error);
  }

  private void notifyContention(TransactionTask task) {
    try {
      contention.onLockContention(task);
    } catch (RuntimeException e) {
      log.warn("lock contention listener failed: {}", e.getClass().getSimpleName());
    }
  }

  /** Waits before inline retry {@code inline} (0-based); false when interrupted. */
  private boolean pause(int inline) {
    long millis = settings.partitionRetryInlineBackoff().toMillis() << Math.min(inline, 20);
    try {
      Thread.sleep(millis);
      return true;
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return false;
    }
  }

  private RetryStream retryStream(int partition) {
    return retryStreams.computeIfAbsent(partition, p -> new RetryStream(redisson, p));
  }

  private static TransactionTask withAttempt(TransactionTask task, int attempt) {
    return new TransactionTask(
        task.tenantId(),
        task.transactionId(),
        task.parentTransactionId(),
        task.enqueuedAt(),
        attempt,
        task.traceparent());
  }

  /** The error code (or class) and message: ids and Jblink messages, no amounts or bodies. */
  private static String describe(RuntimeException e) {
    String kind = e instanceof LedgerException le ? le.code().name() : e.getClass().getSimpleName();
    return e instanceof LedgerException || e instanceof IllegalArgumentException
        ? kind + ": " + e.getMessage()
        : kind;
  }
}
