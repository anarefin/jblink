package com.jblink.ledger.integration.search;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.common.util.RedisKeys;
import com.jblink.ledger.service.SearchReindexService;
import com.jblink.ledger.service.TenantService;
import com.jblink.ledger.service.model.ReindexProgress;
import com.jblink.ledger.service.model.Tenant;
import com.jblink.ledger.service.model.TenantStatus;
import com.jblink.ledger.testsupport.LedgerContainers;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.redisson.Redisson;
import org.redisson.api.RedissonClient;
import org.redisson.config.Config;

/**
 * The reindex job against a real Redis (08 §4, 05 §10; Jblink {@code
 * internal/search/reindex_test.go} and {@code api/search_api_test.go} {@code
 * TestReindexProgressLifecycle}, {@code TestReindexConflictWithTypesense}). Postgres is replaced by
 * scripted sources that read the bound tenant, Typesense by a scripted importer.
 */
class SearchReindexerIT {

  static final Duration DONE = Duration.ofSeconds(20);

  RedissonClient redisson;
  TenantService tenants = mock(TenantService.class);
  final List<String> imported = Collections.synchronizedList(new ArrayList<>());
  final List<String> collectionsInOrder = Collections.synchronizedList(new ArrayList<>());
  final AtomicInteger migrations = new AtomicInteger();
  volatile DocumentImporter importer = SearchReindexerIT::accept;
  volatile CountDownLatch gate = new CountDownLatch(0);
  String tenantA;
  String tenantB;

  @BeforeEach
  void redis() {
    LedgerContainers.startAndMigrate();
    Config config = new Config();
    config.useSingleServer().setAddress(LedgerContainers.redisUrl());
    redisson = Redisson.create(config);
    tenantA = "tnt_reindex_a_" + UUID.randomUUID();
    tenantB = "tnt_reindex_b_" + UUID.randomUUID();
    redisson.getKeys().delete(RedisKeys.Global.reindexAllProgress());
    redisson.getKeys().delete(RedisKeys.Global.reindexAllRunning());
  }

  @AfterEach
  void close() {
    gate.countDown();
    redisson.shutdown();
  }

  static List<Map<String, Object>> accept(String collection, List<Map<String, Object>> docs) {
    return docs.stream().map(d -> Map.<String, Object>of("success", true)).toList();
  }

  /** {@code rows} documents per tenant, each read under the bound tenant. */
  SearchReindexSource source(String collection, int rows) {
    return new SearchReindexSource() {
      @Override
      public String collection() {
        return collection;
      }

      @Override
      public long count() {
        TenantContext.require();
        return rows;
      }

      @Override
      public List<Map<String, Object>> page(int offset, int limit) {
        String tenant = TenantContext.require();
        List<Map<String, Object>> docs = new ArrayList<>();
        for (int i = offset; i < Math.min(rows, offset + limit); i++) {
          docs.add(Map.of("id", tenant + "/" + collection + "/" + i, "tenant_id", tenant));
        }
        return docs;
      }
    };
  }

  SearchReindexer reindexer(Duration timeout) {
    DocumentImporter scripted =
        (collection, docs) -> {
          try {
            gate.await();
          } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
          }
          if (collectionsInOrder.isEmpty() || !collectionsInOrder.getLast().equals(collection)) {
            collectionsInOrder.add(collection);
          }
          List<Map<String, Object>> results = importer.importUpsert(collection, docs);
          docs.forEach(d -> imported.add(String.valueOf(d.get("id"))));
          return results;
        };
    return new SearchReindexer(
        redisson,
        tenants,
        List.of(source("transactions", 1), source("ledgers", 2), source("balances", 3)),
        scripted,
        migrations::incrementAndGet,
        timeout,
        Duration.ofMillis(50),
        Clock.systemUTC());
  }

  ReindexProgress awaitFinished(SearchReindexer r, String tenant) {
    await().atMost(DONE).until(() -> r.progress(tenant).map(p -> !p.running()).orElse(false));
    return r.progress(tenant).orElseThrow();
  }

  static Tenant tenant(String id) {
    return new Tenant(id, id, TenantStatus.ACTIVE, null, false, Map.of(), Map.of(), Instant.now());
  }

  // 05 §10: a tenant reindex runs in the background and walks every collection in import order.
  @Test
  void aTenantReindexUpsertsEveryCollectionInOrderAndCompletes() {
    SearchReindexer r = reindexer(Duration.ofMinutes(30));

    SearchReindexService.Start start = r.start(tenantA, 2);

    assertThat(start.started()).isTrue();
    assertThat(start.progress().status()).isEqualTo(ReindexProgress.IN_PROGRESS);
    assertThat(start.progress().batchSize()).isEqualTo(2);
    ReindexProgress done = awaitFinished(r, tenantA);
    assertThat(done.status()).isEqualTo(ReindexProgress.COMPLETED);
    assertThat(done.phase()).isEqualTo("done");
    assertThat(done.totalRecords()).isEqualTo(6);
    assertThat(done.processedRecords()).isEqualTo(6);
    assertThat(done.completedAt()).isNotNull();
    assertThat(done.errors()).isEmpty();
    assertThat(collectionsInOrder).containsExactly("ledgers", "balances", "transactions");
    assertThat(imported).hasSize(6).allMatch(id -> id.startsWith(tenantA + "/"));
    assertThat(migrations.get()).isEqualTo(1);
  }

  // Jblink TestNewReindexService_ClampsBatchSize: no batch size means 1000.
  @Test
  void aMissingBatchSizeMeansOneThousand() {
    SearchReindexer r = reindexer(Duration.ofMinutes(30));
    assertThat(r.start(tenantA, 0).progress().batchSize()).isEqualTo(1000);
    awaitFinished(r, tenantA);
  }

  // Callers other than the API (the CLI) are clamped to the 1000 cap too.
  @Test
  void aBatchSizeAboveTheCapIsClamped() {
    SearchReindexer r = reindexer(Duration.ofMinutes(30));
    assertThat(r.run(tenantA, 1_000_000).progress().batchSize()).isEqualTo(1000);
  }

  // Jblink TestReindexProgressLifecycle: no reindex started yet.
  @Test
  void noProgressBeforeTheFirstReindex() {
    assertThat(reindexer(Duration.ofMinutes(30)).progress(tenantA)).isEmpty();
  }

  // 06 §3, Jblink TestReindexConflictWithTypesense: two concurrent starts give one start.
  @Test
  void twoConcurrentStartsStartOneJobAndTheOtherSeesItsProgress() throws Exception {
    gate = new CountDownLatch(1);
    SearchReindexer r = reindexer(Duration.ofMinutes(30));
    List<SearchReindexService.Start> starts;
    try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
      CountDownLatch go = new CountDownLatch(1);
      List<Future<SearchReindexService.Start>> f = new ArrayList<>();
      for (int i = 0; i < 2; i++) {
        f.add(
            pool.submit(() -> {
              go.await();
              return r.start(tenantA, 10);
            }));
      }
      go.countDown();
      starts = new ArrayList<>();
      for (Future<SearchReindexService.Start> s : f) {
        starts.add(s.get(10, TimeUnit.SECONDS));
      }
    }

    assertThat(starts).filteredOn(SearchReindexService.Start::started).hasSize(1);
    SearchReindexService.Start refused =
        starts.stream().filter(s -> !s.started()).findFirst().orElseThrow();
    assertThat(refused.progress().status()).isEqualTo(ReindexProgress.IN_PROGRESS);
    assertThat(r.progress(tenantA).orElseThrow().running()).isTrue();

    gate.countDown();
    assertThat(awaitFinished(r, tenantA).status()).isEqualTo(ReindexProgress.COMPLETED);
    // Once finished, the next start is accepted again.
    assertThat(r.start(tenantA, 10).started()).isTrue();
    awaitFinished(r, tenantA);
  }

  // 07 §3: tenant A's running reindex neither blocks tenant B nor shows up in B's progress.
  @Test
  void oneTenantsReindexNeitherBlocksNorShowsInAnothersProgress() {
    gate = new CountDownLatch(1);
    SearchReindexer r = reindexer(Duration.ofMinutes(30));
    assertThat(r.start(tenantA, 10).started()).isTrue();

    assertThat(r.progress(tenantB)).isEmpty();
    assertThat(r.start(tenantB, 10).started()).isTrue();

    gate.countDown();
    awaitFinished(r, tenantA);
    awaitFinished(r, tenantB);
    assertThat(imported.stream().filter(id -> id.startsWith(tenantA + "/"))).hasSize(6);
    assertThat(imported.stream().filter(id -> id.startsWith(tenantB + "/"))).hasSize(6);
    assertThat(redisson.getKeys().countExists(RedisKeys.reindexProgress(tenantA))).isEqualTo(1);
  }

  // 08 §4: the platform admin's reindex reads each tenant under that tenant's own context.
  @Test
  void anAllTenantsReindexReadsEveryTenantUnderItsOwnContext() {
    when(tenants.list(anyInt(), eq(0))).thenReturn(List.of(tenant(tenantA), tenant(tenantB)));
    SearchReindexer r = reindexer(Duration.ofMinutes(30));

    assertThat(r.start(null, 2).started()).isTrue();

    ReindexProgress done = awaitFinished(r, null);
    assertThat(done.status()).isEqualTo(ReindexProgress.COMPLETED);
    assertThat(done.processedRecords()).isEqualTo(12);
    assertThat(imported.stream().filter(id -> id.startsWith(tenantA + "/"))).hasSize(6);
    assertThat(imported.stream().filter(id -> id.startsWith(tenantB + "/"))).hasSize(6);
    // The all-tenants scope is separate from a tenant's own.
    assertThat(r.progress(tenantA).orElseThrow().status()).isEqualTo(ReindexProgress.COMPLETED);
  }

  // Jblink TestStartReindex_RejectedDocumentIsRecordedNotFatal.
  @Test
  void aRefusedDocumentIsRecordedWithoutFailingTheJob() {
    importer =
        (collection, docs) ->
            docs.stream()
                .map(d ->
                    String.valueOf(d.get("id")).endsWith("balances/1")
                        ? Map.<String, Object>of("success", false, "error", "bad field")
                        : Map.<String, Object>of("success", true))
                .toList();
    SearchReindexer r = reindexer(Duration.ofMinutes(30));
    r.start(tenantA, 10);

    ReindexProgress done = awaitFinished(r, tenantA);
    assertThat(done.status()).isEqualTo(ReindexProgress.COMPLETED);
    assertThat(done.errors()).singleElement().asString().contains("balances").contains("bad field");
  }

  // Jblink TestStartReindex_TypesenseDownFails.
  @Test
  void anUnreachableTypesenseFailsTheJob() {
    importer =
        (collection, docs) -> {
          throw TypesenseException.transport(new java.net.ConnectException("refused"));
        };
    SearchReindexer r = reindexer(Duration.ofMinutes(30));
    r.start(tenantA, 10);

    ReindexProgress done = awaitFinished(r, tenantA);
    assertThat(done.status()).isEqualTo(ReindexProgress.FAILED);
    assertThat(done.phase()).isEqualTo("indexing_ledgers");
    assertThat(done.errors()).isNotEmpty();
    // A failed job frees the scope.
    importer = SearchReindexerIT::accept;
    assertThat(r.start(tenantA, 10).started()).isTrue();
    awaitFinished(r, tenantA);
  }

  // Jblink TestStartReindex_PausesOnOutOfMemoryThenResumes.
  @Test
  void memoryBackpressurePausesTheJobUntilTypesenseRecovers() {
    AtomicInteger refusals = new AtomicInteger(3);
    importer =
        (collection, docs) -> {
          if (refusals.getAndDecrement() > 0) {
            throw new TypesenseException(503, "{\"message\":\"Not Ready or Lagging\"}");
          }
          return accept(collection, docs);
        };
    SearchReindexer r = reindexer(Duration.ofMinutes(30));
    r.start(tenantA, 10);

    ReindexProgress done = awaitFinished(r, tenantA);
    assertThat(done.status()).isEqualTo(ReindexProgress.COMPLETED);
    assertThat(done.paused()).isFalse();
    assertThat(done.processedRecords()).isEqualTo(6);
  }

  // 08 §4: the job stops with a failed status after its timeout (30 min by default).
  @Test
  void aJobPastItsTimeoutStopsAsFailed() {
    importer =
        (collection, docs) -> {
          throw new TypesenseException(503, "{\"message\":\"OUT_OF_MEMORY\"}");
        };
    SearchReindexer r = reindexer(Duration.ofMillis(400));
    r.start(tenantA, 10);

    ReindexProgress done = awaitFinished(r, tenantA);
    assertThat(done.status()).isEqualTo(ReindexProgress.FAILED);
    assertThat(done.errors()).anyMatch(e -> e.contains("timed out"));
  }

  // 09 §5: the CLI runs the same job on its own thread and gets the final progress.
  @Test
  void runReturnsTheFinalProgress() {
    SearchReindexService.Start run = reindexer(Duration.ofMinutes(30)).run(tenantA, 4);
    assertThat(run.started()).isTrue();
    assertThat(run.progress().status()).isEqualTo(ReindexProgress.COMPLETED);
    assertThat(run.progress().processedRecords()).isEqualTo(6);
  }
}
