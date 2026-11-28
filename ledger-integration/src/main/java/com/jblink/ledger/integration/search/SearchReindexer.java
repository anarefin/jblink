package com.jblink.ledger.integration.search;

import com.jblink.ledger.common.exception.LedgerException;
import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.service.SearchReindexService;
import com.jblink.ledger.service.TenantService;
import com.jblink.ledger.service.domain.SearchCollections;
import com.jblink.ledger.service.model.ReindexProgress;
import com.jblink.ledger.service.model.Tenant;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.redisson.api.RedissonClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The reindex job (08 §4; Jblink {@code ReindexService.StartReindex}). It makes sure the
 * collections exist, then walks every {@link SearchReindexSource} in {@link SearchCollections#ALL}
 * order, in batches of {@code batch_size}, upserting into the existing shared collections. Unlike
 * Jblink it never drops a collection: they hold every tenant's documents.
 *
 * <p>A tenant's rows are always read under that tenant ({@link TenantContext#callAs}), so RLS
 * applies. The all-tenants job claims each tenant's own scope in turn, so it never runs alongside
 * that tenant's own reindex; a tenant whose reindex is already running is skipped and noted.
 *
 * <p>A document Typesense refuses is recorded and the job goes on. Memory backpressure (503 or
 * {@code OUT_OF_MEMORY}) pauses the job and retries the batch every {@code
 * backpressure-retry-interval}. Any other failure, or passing {@code timeout} (30 min), stops the
 * job as {@code failed}.
 */
public class SearchReindexer implements SearchReindexService {

  private static final Logger log = LoggerFactory.getLogger(SearchReindexer.class);
  static final int MAX_ERRORS = 100;
  private static final int TENANT_PAGE = 100;
  private static final Duration MARKER_MARGIN = Duration.ofMinutes(5);

  private final ReindexStore store;
  private final TenantService tenants;
  private final List<SearchReindexSource> sources;
  private final @Nullable DocumentImporter importer;
  private final Runnable ensureCollections;
  private final Duration timeout;
  private final Duration backpressureRetry;
  private final Clock clock;

  /** {@code importer} is {@code null} when search is disabled. */
  public SearchReindexer(
      RedissonClient redisson,
      TenantService tenants,
      List<SearchReindexSource> sources,
      @Nullable DocumentImporter importer,
      Runnable ensureCollections,
      Duration timeout,
      Duration backpressureRetry,
      Clock clock) {
    this.store = new ReindexStore(redisson);
    this.tenants = tenants;
    this.sources =
        sources.stream()
            .sorted(Comparator.comparingInt(s -> SearchCollections.rank(s.collection())))
            .toList();
    this.importer = importer;
    this.ensureCollections = ensureCollections;
    this.timeout = timeout;
    this.backpressureRetry = backpressureRetry;
    this.clock = clock;
  }

  @Override
  public boolean enabled() {
    return importer != null;
  }

  @Override
  public Start start(@Nullable String tenantId, int batchSize) {
    return begin(tenantId, batchSize, true);
  }

  @Override
  public Start run(@Nullable String tenantId, int batchSize) {
    return begin(tenantId, batchSize, false);
  }

  @Override
  public Optional<ReindexProgress> progress(@Nullable String tenantId) {
    return store.progress(new ReindexStore.Scope(tenantId), clock.instant());
  }

  /**
   * Whether a fresh Typesense should be filled from Postgres (08 §4; Jblink {@code ShouldReindex}):
   * every collection is empty while some tenant has rows.
   *
   * @param indexedDocuments the number of documents in a collection
   */
  public boolean needsInitialReindex(java.util.function.ToLongFunction<String> indexedDocuments) {
    for (String collection : SearchCollections.ALL) {
      if (indexedDocuments.applyAsLong(collection) > 0) {
        return false;
      }
    }
    for (int offset = 0; ; offset += TENANT_PAGE) {
      List<Tenant> page = tenants.list(TENANT_PAGE, offset);
      for (Tenant t : page) {
        boolean hasRows =
            TenantContext.callAs(t.tenantId(), () -> sources.stream().anyMatch(s -> s.count() > 0));
        if (hasRows) {
          return true;
        }
      }
      if (page.size() < TENANT_PAGE) {
        return false;
      }
    }
  }

  private Start begin(@Nullable String tenantId, int requestedBatch, boolean background) {
    requireEnabled();
    int batchSize =
        requestedBatch <= 0 ? DEFAULT_BATCH_SIZE : Math.min(requestedBatch, MAX_BATCH_SIZE);
    ReindexStore.Scope scope = new ReindexStore.Scope(tenantId);
    Instant now = clock.instant();
    Instant deadline = now.plus(timeout);
    Tracker tracker = new Tracker(scope, batchSize, now);
    String jobId = UUID.randomUUID().toString();
    Optional<ReindexProgress> running =
        store.claim(scope, jobId, timeout.plus(MARKER_MARGIN), tracker.snapshot());
    if (running.isPresent()) {
      return new Start(false, running.get());
    }
    log.info("search reindex of {} started (batch size {})", scope, batchSize);
    if (background) {
      ReindexProgress first = tracker.snapshot();
      Thread.ofVirtual().name("search-reindex").start(() -> execute(tracker, jobId, deadline));
      return new Start(true, first);
    }
    return new Start(true, execute(tracker, jobId, deadline));
  }

  private void requireEnabled() {
    if (importer == null) {
      throw new com.jblink.ledger.common.exception.InternalErrorException(
          com.jblink.ledger.common.exception.ErrorCode.SRCH_FAILED, "search is not enabled");
    }
  }

  private ReindexProgress execute(Tracker tracker, String jobId, Instant deadline) {
    try {
      tracker.phase("create_collections");
      ensureCollections.run();
      String tenantId = tracker.scope.tenantId();
      if (tenantId != null) {
        walk(tenantId, List.of(tracker), deadline);
      } else {
        walkAllTenants(tracker, deadline);
      }
      tracker.finish(ReindexProgress.COMPLETED, "done", null);
      log.info(
          "search reindex of {} completed: {} records",
          tracker.scope,
          tracker.snapshot().processedRecords());
    } catch (TimedOut e) {
      tracker.finish(ReindexProgress.FAILED, null, "reindex timed out after " + timeout);
      log.error("search reindex of {} timed out after {}", tracker.scope, timeout);
    } catch (RuntimeException e) {
      tracker.finish(ReindexProgress.FAILED, null, describe(e));
      log.error("search reindex of {} failed in {}: {}", tracker.scope, tracker.phase, describe(e));
    } finally {
      store.release(tracker.scope, jobId);
    }
    return tracker.snapshot();
  }

  private void walkAllTenants(Tracker all, Instant deadline) {
    for (int offset = 0; ; offset += TENANT_PAGE) {
      List<Tenant> page = tenants.list(TENANT_PAGE, offset);
      for (Tenant t : page) {
        checkDeadline(deadline);
        ReindexStore.Scope scope = new ReindexStore.Scope(t.tenantId());
        Tracker own = new Tracker(scope, all.batchSize, clock.instant());
        String jobId = UUID.randomUUID().toString();
        Duration left = Duration.between(clock.instant(), deadline).plus(MARKER_MARGIN);
        if (store.claim(scope, jobId, left, own.snapshot()).isPresent()) {
          all.error("tenant " + t.tenantId() + " skipped: its own reindex is running");
          continue;
        }
        try {
          walk(t.tenantId(), List.of(own, all), deadline);
          own.finish(ReindexProgress.COMPLETED, "done", null);
        } catch (RuntimeException e) {
          own.finish(
              ReindexProgress.FAILED,
              null,
              e instanceof TimedOut ? "reindex timed out" : describe(e));
          throw e;
        } finally {
          store.release(scope, jobId);
        }
      }
      if (page.size() < TENANT_PAGE) {
        return;
      }
    }
  }

  /** Walks every collection of {@code tenantId}, reporting to each of {@code trackers}. */
  private void walk(String tenantId, List<Tracker> trackers, Instant deadline) {
    for (SearchReindexSource source : sources) {
      String collection = source.collection();
      trackers.forEach(t -> t.phase("indexing_" + collection));
      long count = TenantContext.callAs(tenantId, source::count);
      trackers.forEach(t -> t.addTotal(count));
      int batch = trackers.getFirst().batchSize;
      for (int offset = 0; ; offset += batch) {
        checkDeadline(deadline);
        int from = offset;
        List<Map<String, Object>> docs =
            TenantContext.callAs(tenantId, () -> source.page(from, batch));
        if (docs.isEmpty()) {
          break;
        }
        upsert(collection, docs, trackers, deadline);
        trackers.forEach(t -> t.addProcessed(docs.size()));
        if (docs.size() < batch) {
          break;
        }
      }
    }
  }

  private void upsert(
      String collection, List<Map<String, Object>> docs, List<Tracker> trackers, Instant deadline) {
    DocumentImporter imports = java.util.Objects.requireNonNull(importer);
    while (true) {
      List<Map<String, Object>> results;
      try {
        results = imports.importUpsert(collection, docs);
      } catch (TypesenseException e) {
        if (!e.isBackpressure()) {
          throw e;
        }
        pause(trackers, "typesense backpressure (" + e.status() + ")", deadline);
        continue;
      }
      boolean outOfMemory = false;
      List<String> refused = new ArrayList<>();
      for (int i = 0; i < docs.size(); i++) {
        Map<String, Object> r = i < results.size() ? results.get(i) : Map.of();
        if (Boolean.TRUE.equals(r.get("success"))) {
          continue;
        }
        String error = String.valueOf(r.getOrDefault("error", "no result"));
        if (TypesenseException.isOutOfMemory(error)) {
          outOfMemory = true;
          break;
        }
        refused.add(
            collection + " document " + docs.get(i).get("id") + " refused: " + bound(error));
      }
      if (outOfMemory) {
        // Upserts are idempotent: resend the whole batch once Typesense has memory again.
        pause(trackers, "typesense out of memory", deadline);
        continue;
      }
      trackers.forEach(t -> {
        t.resume();
        refused.forEach(t::error);
      });
      return;
    }
  }

  private void pause(List<Tracker> trackers, String reason, Instant deadline) {
    trackers.forEach(t -> t.pause(reason));
    Duration left = Duration.between(clock.instant(), deadline);
    if (left.isNegative() || left.isZero()) {
      throw new TimedOut();
    }
    try {
      Thread.sleep(left.compareTo(backpressureRetry) < 0 ? left : backpressureRetry);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("interrupted", e);
    }
    checkDeadline(deadline);
  }

  private void checkDeadline(Instant deadline) {
    if (clock.instant().isAfter(deadline)) {
      throw new TimedOut();
    }
  }

  /** A failure description without row data: Typesense's bounded answer or the error's type. */
  private static String describe(RuntimeException e) {
    if (e instanceof TypesenseException || e instanceof LedgerException) {
      return bound(String.valueOf(e.getMessage()));
    }
    return e.getClass().getSimpleName();
  }

  private static String bound(String text) {
    return text.length() <= 200 ? text : text.substring(0, 200);
  }

  private static final class TimedOut extends RuntimeException {
    private static final long serialVersionUID = 1L;

    TimedOut() {
      super("reindex timed out", null, false, false);
    }
  }

  /** The progress of one scope, saved to Redis on every change. */
  private final class Tracker {

    final ReindexStore.Scope scope;
    final int batchSize;
    final Instant startedAt;
    String status = ReindexProgress.IN_PROGRESS;
    String phase = "starting";
    long total;
    long processed;
    final List<String> errors = new ArrayList<>();
    @Nullable Instant completedAt;
    @Nullable String pauseReason;
    @Nullable Instant pausedAt;

    Tracker(ReindexStore.Scope scope, int batchSize, Instant startedAt) {
      this.scope = scope;
      this.batchSize = batchSize;
      this.startedAt = startedAt;
    }

    synchronized ReindexProgress snapshot() {
      return new ReindexProgress(
          status,
          phase,
          total,
          processed,
          errors,
          startedAt,
          completedAt,
          pausedAt != null,
          pauseReason,
          pausedAt,
          batchSize);
    }

    synchronized void phase(String phase) {
      this.phase = phase;
      save();
    }

    synchronized void addTotal(long n) {
      total += n;
      save();
    }

    synchronized void addProcessed(long n) {
      processed += n;
      save();
    }

    synchronized void error(String error) {
      if (errors.size() < MAX_ERRORS) {
        errors.add(error);
      } else if (errors.size() == MAX_ERRORS) {
        errors.add("more errors omitted");
      }
      save();
    }

    synchronized void pause(String reason) {
      if (pausedAt == null) {
        pausedAt = clock.instant();
        pauseReason = reason;
        save();
      }
    }

    synchronized void resume() {
      if (pausedAt != null) {
        pausedAt = null;
        pauseReason = null;
        save();
      }
    }

    synchronized void finish(String status, @Nullable String phase, @Nullable String error) {
      this.status = status;
      if (phase != null) {
        this.phase = phase;
      }
      if (error != null) {
        errors.add(error);
      }
      pausedAt = null;
      pauseReason = null;
      completedAt = clock.instant();
      save();
    }

    private void save() {
      store.save(scope, snapshot());
    }
  }
}
