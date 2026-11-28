package com.jblink.ledger.queue.support;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

class ExecutorShutdownTest {

  @Test
  void workThatOutlivesTheTimeoutIsInterrupted() throws InterruptedException {
    ExecutorService executor = Executors.newSingleThreadExecutor();
    CountDownLatch started = new CountDownLatch(1);
    AtomicBoolean interrupted = new AtomicBoolean();
    executor.execute(() -> {
      started.countDown();
      try {
        Thread.sleep(60_000);
      } catch (InterruptedException e) {
        interrupted.set(true);
      }
    });
    started.await();

    ExecutorShutdown.shutdown(executor, Duration.ofMillis(50));

    assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
    assertThat(interrupted).isTrue();
  }

  @Test
  void idleExecutorsStopAtOnce() {
    ExecutorService executor = Executors.newSingleThreadExecutor();
    ExecutorShutdown.shutdown(executor, Duration.ofSeconds(10));
    assertThat(executor.isTerminated()).isTrue();
  }
}
