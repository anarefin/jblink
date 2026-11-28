package com.jblink.ledger.service;

import com.jblink.ledger.service.model.IndexTask;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * Indexes a batch of {@link IndexTask}s into the search engine (08 §4); the queue's index workers
 * call it and ledger-integration implements it over Typesense.
 */
@FunctionalInterface
public interface SearchIndexing {

  /**
   * The outcome of one batch.
   *
   * @param backpressure the engine could not take the batch now (nothing failed; retry it whole)
   * @param overloaded the backpressure was the engine's own 503 or out-of-memory answer (counted),
   *     not an unreachable server
   * @param reason why, for the log; never a document
   * @param failed task index to the reason it failed; empty when all succeeded
   */
  record Result(
      boolean backpressure,
      boolean overloaded,
      @Nullable String reason,
      Map<Integer, String> failed) {

    public Result {
      failed = Map.copyOf(failed);
    }
  }

  Result index(List<IndexTask> tasks);
}
