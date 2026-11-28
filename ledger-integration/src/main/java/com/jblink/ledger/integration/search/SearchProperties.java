package com.jblink.ledger.integration.search;

import com.jblink.ledger.queue.index.IndexWorker;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code ledger.search.*} (08 §4, 09 §1.1, §2).
 *
 * @param typesense the server; an empty {@code url} turns search off
 * @param backpressureRetryInterval how long the indexer waits before retrying a batch Typesense
 *     refused at its memory limit or with 503; such a retry is not an attempt ({@code
 *     JBLINK_TYPESENSE_BACKPRESSURE_RETRY_INTERVAL})
 * @param requestTimeout per Typesense request
 * @param indexBatchSize index tasks imported together
 * @param indexMaxAttempts failed attempts before an index task is dropped
 * @param indexConsumers indexer threads per worker instance
 * @param visibilityTimeout an index task unacknowledged this long is claimed again
 * @param schemaAttempts start-up tries to create or patch the collections
 * @param schemaRetryBackoff the first wait between them, doubled each time
 * @param refreshDedupTtl how long a queued refresh suppresses another for the same document
 */
@ConfigurationProperties("ledger.search")
public record SearchProperties(
    @DefaultValue Typesense typesense,
    @DefaultValue("5s") Duration backpressureRetryInterval,
    @DefaultValue("5s") Duration requestTimeout,
    @DefaultValue("100") int indexBatchSize,
    @DefaultValue("5") int indexMaxAttempts,
    @DefaultValue("1") int indexConsumers,
    @DefaultValue("30s") Duration visibilityTimeout,
    @DefaultValue("5") int schemaAttempts,
    @DefaultValue("2s") Duration schemaRetryBackoff,
    @DefaultValue("1h") Duration refreshDedupTtl) {

  /** The settings of the queue's index workers, polling up to {@code pollTimeout}. */
  public IndexWorker.Options indexWorkerOptions(Duration pollTimeout) {
    return new IndexWorker.Options(
        indexConsumers,
        indexBatchSize,
        indexMaxAttempts,
        visibilityTimeout,
        backpressureRetryInterval,
        pollTimeout);
  }

  /**
   * The Typesense server.
   *
   * @param url {@code JBLINK_TYPESENSE_DNS}
   * @param apiKey the admin key ({@code JBLINK_TYPESENSE_KEY}); never logged
   */
  public record Typesense(@DefaultValue("") String url, @DefaultValue("") String apiKey) {

    @Override
    public String toString() {
      return "Typesense[url=" + url + ", apiKey=" + (apiKey.isEmpty() ? "" : "****") + "]";
    }
  }

  public SearchProperties {
    if (indexBatchSize < 1 || indexMaxAttempts < 1 || indexConsumers < 1 || schemaAttempts < 1) {
      throw new IllegalArgumentException(
          "ledger.search.index-batch-size, index-max-attempts, index-consumers and"
              + " schema-attempts must be at least 1");
    }
  }

  /** Search is on when a Typesense URL is configured. */
  public boolean enabled() {
    return !typesense.url().isBlank();
  }
}
