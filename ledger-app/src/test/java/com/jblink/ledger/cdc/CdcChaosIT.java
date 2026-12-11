package com.jblink.ledger.cdc;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;

/**
 * Jledger 13 Phase 3 gate: Kafka, then Debezium, is SIGKILLed while transactions keep being posted.
 * {@code GET /events} stays gap-free throughout (the app never depends on Kafka), and once both are
 * back every event reaches Kafka: none lost, each processed once by a deduping consumer.
 */
@Tag("cdc")
@Tag("chaos")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class CdcChaosIT extends CdcItSupport {

  @Test
  void killingKafkaThenDebeziumMidTrafficLosesNoEvent() throws Exception {
    newTenant();
    stack.startDebezium();
    AtomicBoolean stop = new AtomicBoolean();
    AtomicInteger posted = new AtomicInteger();
    ExecutorService traffic = Executors.newSingleThreadExecutor();
    Future<?> load =
        traffic.submit(() -> {
          while (!stop.get()) {
            pay();
            posted.incrementAndGet();
          }
          return null;
        });
    try (DedupingEventConsumer consumer =
        new DedupingEventConsumer(stack.bootstrapServers(), tenantId)) {
      awaitPosted(posted, 10);
      awaitAll(consumer, feed(), Duration.ofMinutes(2)); // the pipeline is flowing

      // Kafka down: the ledger keeps committing and the feed stays gap-free.
      CdcStack.kill(stack.kafka);
      int atKafkaKill = posted.get();
      awaitPosted(posted, atKafkaKill + 20);
      assertGapFree(feed());
      CdcStack.restart(stack.kafka);
      CdcStack.restart(stack.debezium); // only if it gave up while Kafka was away

      // Debezium down mid-traffic: the slot holds the WAL until it is back.
      awaitPosted(posted, posted.get() + 10);
      CdcStack.kill(stack.debezium);
      int atDebeziumKill = posted.get();
      awaitPosted(posted, atDebeziumKill + 20);
      assertGapFree(feed());
      CdcStack.restart(stack.debezium);
      awaitPosted(posted, posted.get() + 10);

      stop.set(true);
      load.get();
      List<FeedEvent> feed = feed();
      assertGapFree(feed);
      assertThat(feed).hasSize(3 + posted.get());

      awaitAll(consumer, feed, Duration.ofMinutes(3));
      for (int i = 0; i < 4; i++) {
        consumer.poll();
      }
      assertThat(consumer.processed().keySet())
          .containsExactlyInAnyOrderElementsOf(feed.stream().map(FeedEvent::eventId).toList());
      // Redeliveries after the kills are expected; the consumer counts them but processes once.
      assertThat(consumer.deliveries() - consumer.duplicates()).isEqualTo(feed.size());
      assertThat(CdcStack.running(stack.debezium)).isTrue();
    } finally {
      stop.set(true);
      traffic.shutdownNow();
    }
  }

  private static void awaitPosted(AtomicInteger posted, int atLeast) throws InterruptedException {
    long deadline = System.nanoTime() + Duration.ofMinutes(1).toNanos();
    while (posted.get() < atLeast) {
      if (System.nanoTime() > deadline) {
        throw new AssertionError("traffic stalled at " + posted.get() + " transactions");
      }
      Thread.sleep(50);
    }
  }
}
