package com.jblink.ledger.queue.support;

import java.time.Duration;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;

/** How a runner stops its executor: no new work, a bounded wait, then interruption. */
public final class ExecutorShutdown {

  private ExecutorShutdown() {}

  /**
   * Shuts {@code executor} down and waits up to {@code timeout} for running work; past it, or when
   * the caller is interrupted, the work is interrupted (and the caller's interrupt kept).
   */
  public static void shutdown(ExecutorService executor, Duration timeout) {
    executor.shutdown();
    try {
      if (!executor.awaitTermination(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
        executor.shutdownNow();
      }
    } catch (InterruptedException e) {
      executor.shutdownNow();
      Thread.currentThread().interrupt();
    }
  }
}
