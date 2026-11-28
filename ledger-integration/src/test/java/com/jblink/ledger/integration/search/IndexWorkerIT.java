package com.jblink.ledger.integration.search;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.common.util.RedisKeys;
import com.jblink.ledger.queue.index.IndexDispatcher;
import com.jblink.ledger.queue.index.IndexWorker;
import com.jblink.ledger.service.model.IndexTask;
import com.jblink.ledger.service.outbox.OutboxEvent;
import com.jblink.ledger.service.outbox.OutboxEventType;
import com.jblink.ledger.testsupport.LedgerContainers;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.redisson.Redisson;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;
import org.redisson.config.Config;

/**
 * The index queue against a real Redis (08 §4, 09 §2): the dispatcher's refresh deduplication,
 * backpressure retried every interval without counting an attempt, and ordinary failures retried up
 * to the attempt limit. Typesense is replaced by a scripted importer.
 */
class IndexWorkerIT {

  static final String TENANT = "tnt_index_it";

  RedissonClient redisson;
  SimpleMeterRegistry meters = new SimpleMeterRegistry();
  final AtomicInteger calls = new AtomicInteger();
  volatile DocumentImporter importer;
  IndexWorker worker;

  @BeforeEach
  void redis() {
    LedgerContainers.startAndMigrate();
    Config config = new Config();
    config.useSingleServer().setAddress(LedgerContainers.redisUrl());
    redisson = Redisson.create(config);
    redisson.getKeys().delete(RedisKeys.Global.indexStream());
  }

  @AfterEach
  void close() {
    if (worker != null) {
      worker.stop();
    }
    redisson.shutdown();
  }

  void startWorker() {
    SearchDocumentSource ledgers =
        new SearchDocumentSource() {
          @Override
          public String collection() {
            return "ledgers";
          }

          @Override
          public List<Map<String, Object>> load(String id, boolean refresh) {
            return List.of(Map.of("id", id, "tenant_id", TenantContext.require()));
          }
        };
    DocumentImporter scripted =
        (collection, docs) -> {
          calls.incrementAndGet();
          return importer.importUpsert(collection, docs);
        };
    worker =
        new IndexWorker(
            redisson,
            new SearchIndexer(List.of(ledgers), scripted, (c, id, t) -> {}).asPort(),
            properties().indexWorkerOptions(Duration.ofMillis(200)),
            "index-it",
            meters);
    worker.start();
  }

  static SearchProperties properties() {
    return new SearchProperties(
        new SearchProperties.Typesense("http://unused", "k"),
        Duration.ofMillis(100),
        Duration.ofSeconds(1),
        10,
        3,
        1,
        Duration.ofSeconds(30),
        1,
        Duration.ofMillis(10),
        Duration.ofMinutes(5));
  }

  void enqueue(IndexTask task) {
    new IndexDispatcher(redisson, true, Duration.ofMinutes(5)).dispatch(event(task));
  }

  static OutboxEvent event(IndexTask task) {
    return new OutboxEvent(
        1,
        task.tenantId(),
        OutboxEventType.INDEX,
        task.collection(),
        task.documentId(),
        null,
        task.toPayload(),
        0,
        5,
        Instant.now());
  }

  static IndexTask task(String id, IndexTask.Mode mode) {
    return new IndexTask(TENANT, "ledgers", id, mode, List.of(), 0);
  }

  long streamSize() {
    return redisson.getStream(RedisKeys.Global.indexStream(), StringCodec.INSTANCE).size();
  }

  double counter(String name) {
    var c = meters.find(name).counter();
    return c == null ? 0 : c.count();
  }

  @Test
  void backpressureIsRetriedEveryIntervalWithoutCountingAnAttempt() {
    AtomicInteger refusals = new AtomicInteger(3);
    importer =
        (collection, docs) -> {
          if (refusals.getAndDecrement() > 0) {
            throw new TypesenseException(503, "Not Ready or Lagging");
          }
          return docs.stream().map(d -> Map.<String, Object>of("success", true)).toList();
        };
    startWorker();
    enqueue(task("ldg_bp", IndexTask.Mode.UPSERT));

    await().atMost(Duration.ofSeconds(10)).until(() -> streamSize() == 0 && calls.get() == 4);
    // Three refusals is more than index-max-attempts (3): none of them was an attempt.
    assertThat(counter(IndexWorker.BACKPRESSURE_METRIC)).isEqualTo(3);
    assertThat(counter(IndexWorker.FAILED_METRIC)).isZero();
  }

  @Test
  void anOutOfMemoryAnswerIsBackpressureToo() {
    AtomicInteger refusals = new AtomicInteger(1);
    importer =
        (collection, docs) ->
            refusals.getAndDecrement() > 0
                ? List.of(Map.of("success", false, "error", "OUT_OF_MEMORY", "code", 422))
                : List.of(Map.of("success", true));
    startWorker();
    enqueue(task("ldg_oom", IndexTask.Mode.UPSERT));
    await().atMost(Duration.ofSeconds(10)).until(() -> streamSize() == 0 && calls.get() == 2);
    assertThat(counter(IndexWorker.BACKPRESSURE_METRIC)).isEqualTo(1);
  }

  @Test
  void otherFailuresAreRetriedUpToTheAttemptLimitThenDropped() {
    importer = (collection, docs) -> List.of(Map.of("success", false, "error", "bad field"));
    startWorker();
    enqueue(task("ldg_bad", IndexTask.Mode.UPSERT));
    await()
        .atMost(Duration.ofSeconds(10))
        .until(() -> counter(IndexWorker.FAILED_METRIC) == 1 && streamSize() == 0);
    assertThat(calls.get()).isEqualTo(3);
    assertThat(counter(IndexWorker.BACKPRESSURE_METRIC)).isZero();
  }

  @Test
  void aQueuedRefreshAbsorbsLaterRefreshesOfTheSameDocumentUntilItRuns() {
    enqueue(task("ldg_r", IndexTask.Mode.REFRESH));
    enqueue(task("ldg_r", IndexTask.Mode.REFRESH));
    enqueue(task("ldg_other", IndexTask.Mode.REFRESH));
    enqueue(task("ldg_r", IndexTask.Mode.UPSERT));
    assertThat(streamSize()).isEqualTo(3);

    importer =
        (collection, docs) ->
            docs.stream().map(d -> Map.<String, Object>of("success", true)).toList();
    startWorker();
    await().atMost(Duration.ofSeconds(10)).until(() -> streamSize() == 0);
    // Run: the next metadata update queues a refresh again.
    enqueue(task("ldg_r", IndexTask.Mode.REFRESH));
    await().atMost(Duration.ofSeconds(10)).until(() -> streamSize() == 0 && calls.get() >= 2);
  }

  @Test
  void withSearchDisabledTheDispatcherDoesNothing() {
    new IndexDispatcher(redisson, false, Duration.ofMinutes(5))
        .dispatch(event(task("ldg_off", IndexTask.Mode.UPSERT)));
    assertThat(streamSize()).isZero();
  }
}
