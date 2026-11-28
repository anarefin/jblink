package com.jblink.ledger.service;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

/**
 * JVM-local {@link AtomicBatchMarks} for service tests (the Redis adapter is in {@code
 * ledger-queue}). {@link #failNextMarks} simulates Redis refusing the failed mark; {@link
 * #failBatchAfterChecks} simulates a worker failing a batch while its request is still running.
 */
@Component
public class InProcessAtomicBatchMarks implements AtomicBatchMarks {

  private final Set<String> failed = ConcurrentHashMap.newKeySet();
  private final Set<String> rolledBack = ConcurrentHashMap.newKeySet();
  private final AtomicInteger failMarks = new AtomicInteger();
  private final AtomicInteger checksBeforeFailure = new AtomicInteger(-1);

  /** The next {@code count} {@link #markFailed} calls throw. */
  public void failNextMarks(int count) {
    failMarks.set(count);
  }

  public void failNextMark() {
    failNextMarks(1);
  }

  /** After {@code checks} more {@link #isFailed} calls, the batch then checked is failed. */
  public void failBatchAfterChecks(int checks) {
    checksBeforeFailure.set(checks);
  }

  @Override
  public void markFailed(String tenantId, String batchId) {
    if (failMarks.getAndUpdate(n -> Math.max(0, n - 1)) > 0) {
      throw new IllegalStateException("injected: redis unavailable");
    }
    failed.add(tenantId + ":" + batchId);
  }

  @Override
  public boolean isFailed(String tenantId, String batchId) {
    if (checksBeforeFailure.get() >= 0 && checksBeforeFailure.getAndDecrement() == 0) {
      failed.add(tenantId + ":" + batchId);
    }
    return failed.contains(tenantId + ":" + batchId);
  }

  @Override
  public boolean markRolledBack(String tenantId, String batchId) {
    return rolledBack.add(tenantId + ":" + batchId);
  }

  @Override
  public boolean isRolledBack(String tenantId, String batchId) {
    return rolledBack.contains(tenantId + ":" + batchId);
  }

  private final Map<String, Progress> progress = new ConcurrentHashMap<>();
  private final Set<String> reported = ConcurrentHashMap.newKeySet();

  private static final class Progress {
    final int size;
    int queued;
    final Set<String> pending = new HashSet<>();

    Progress(int size) {
      this.size = size;
    }
  }

  @Override
  public void track(String tenantId, String batchId, int size) {
    progress.put(tenantId + ":" + batchId, new Progress(size));
  }

  @Override
  public void register(String tenantId, String batchId, List<String> tasks) {
    Progress p = progress.get(tenantId + ":" + batchId);
    if (p == null) {
      return;
    }
    synchronized (p) {
      p.pending.addAll(tasks);
      p.queued++;
    }
  }

  @Override
  public OptionalInt landed(String tenantId, String batchId, @Nullable String task) {
    String key = tenantId + ":" + batchId;
    Progress p = progress.get(key);
    if (failed.contains(key) || p == null) {
      return OptionalInt.empty();
    }
    synchronized (p) {
      if (task != null) {
        p.pending.remove(task);
      }
      if (p.queued < p.size || !p.pending.isEmpty() || !reported.add(key)) {
        return OptionalInt.empty();
      }
      return OptionalInt.of(p.size);
    }
  }
}
