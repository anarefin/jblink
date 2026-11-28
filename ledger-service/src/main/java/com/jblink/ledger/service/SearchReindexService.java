package com.jblink.ledger.service;

import com.jblink.ledger.service.model.ReindexProgress;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/**
 * Rebuilds the Typesense documents of one tenant, or of every tenant, from Postgres (08 §4, 05 §10;
 * Jblink {@code internal/search/reindex.go}). A tenant's documents are always read under that
 * tenant's context, so RLS applies per tenant. Progress lives in Redis under tenant-prefixed keys
 * (07 §3): one tenant never reads or blocks another tenant's reindex.
 *
 * <p>A {@code tenantId} of {@code null} is the all-tenants scope of the platform admin; it is a
 * separate scope from every tenant's own.
 */
public interface SearchReindexService {

  /** The batch size when the caller sends none (05 §10). */
  int DEFAULT_BATCH_SIZE = 1000;

  /** The largest batch: 05 §10 gives no range, so the default is also the cap. */
  int MAX_BATCH_SIZE = 1000;

  /** Whether search is configured; when not, reindexing is unavailable (08 §4). */
  boolean enabled();

  /**
   * Starts a background reindex of the scope, unless one is already running there.
   *
   * @param batchSize rows read and upserted together; {@code <= 0} means {@link
   *     #DEFAULT_BATCH_SIZE}, and more than {@link #MAX_BATCH_SIZE} is clamped to it
   */
  Start start(@Nullable String tenantId, int batchSize);

  /**
   * Runs a reindex of the scope on the calling thread and returns its final progress (the {@code
   * reindex} CLI command, 09 §5).
   */
  Start run(@Nullable String tenantId, int batchSize);

  /** The progress of the scope's latest reindex, or empty if none was started. */
  Optional<ReindexProgress> progress(@Nullable String tenantId);

  /**
   * The outcome of a start.
   *
   * @param started false when a reindex of the scope was already running
   * @param progress the new job's progress, or the running one's when not started
   */
  record Start(boolean started, ReindexProgress progress) {}
}
