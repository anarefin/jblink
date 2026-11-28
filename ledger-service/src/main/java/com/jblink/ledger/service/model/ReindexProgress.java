package com.jblink.ledger.service.model;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * The progress of one reindex (05 §10), Jblink's {@code ReindexProgress}.
 *
 * @param status {@value #IN_PROGRESS}, {@value #COMPLETED} or {@value #FAILED}
 * @param phase the step running or last run: {@code starting}, {@code create_collections}, {@code
 *     indexing_<collection>}, {@code done}
 * @param totalRecords rows found so far in the collections walked
 * @param processedRecords rows read and sent to Typesense
 * @param errors documents Typesense refused and why the job failed; ids only, never field values
 * @param paused whether the job waits for Typesense memory backpressure to clear
 * @param batchSize rows read and upserted together
 */
public record ReindexProgress(
    String status,
    String phase,
    long totalRecords,
    long processedRecords,
    @JsonInclude(JsonInclude.Include.NON_EMPTY) List<String> errors,
    Instant startedAt,
    @JsonInclude(JsonInclude.Include.NON_NULL) @Nullable Instant completedAt,
    boolean paused,
    @JsonInclude(JsonInclude.Include.NON_NULL) @Nullable String pauseReason,
    @JsonInclude(JsonInclude.Include.NON_NULL) @Nullable Instant pausedAt,
    int batchSize) {

  public static final String IN_PROGRESS = "in_progress";
  public static final String COMPLETED = "completed";
  public static final String FAILED = "failed";

  public ReindexProgress {
    // Absent when read back from JSON written with NON_EMPTY.
    errors = errors == null ? List.of() : List.copyOf(errors);
  }

  public boolean running() {
    return IN_PROGRESS.equals(status);
  }
}
