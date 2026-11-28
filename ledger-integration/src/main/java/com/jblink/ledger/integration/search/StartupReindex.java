package com.jblink.ledger.integration.search;

import com.jblink.ledger.service.SearchReindexService;
import java.util.function.ToLongFunction;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;

/**
 * Fills a fresh Typesense once at start-up (08 §4; Jblink {@code TryReindexIfNeeded}): on the
 * leader, the instance whose {@link SearchSchemaBootstrap} migrated the collections, and only when
 * every collection is empty while Postgres has rows. It runs the all-tenants reindex in the
 * background, so start-up never waits for it.
 */
public class StartupReindex implements SmartLifecycle {

  private static final Logger log = LoggerFactory.getLogger(StartupReindex.class);

  private final SearchSchemaBootstrap bootstrap;
  private final SearchReindexer reindexer;
  private final ToLongFunction<String> indexedDocuments;
  private volatile boolean running;

  public StartupReindex(
      SearchSchemaBootstrap bootstrap,
      SearchReindexer reindexer,
      ToLongFunction<String> indexedDocuments) {
    this.bootstrap = bootstrap;
    this.reindexer = reindexer;
    this.indexedDocuments = indexedDocuments;
  }

  @Override
  public synchronized void start() {
    if (running) {
      return;
    }
    running = true;
    var _ =
        bootstrap
            .completion()
            .thenAcceptAsync(
                leader -> {
                  if (leader && running) {
                    runIfNeeded();
                  }
                },
                r -> Thread.ofVirtual().name("search-startup-reindex").start(r));
  }

  /** Starts the all-tenants reindex if Typesense is empty and Postgres is not; true if started. */
  public boolean runIfNeeded() {
    try {
      if (!reindexer.needsInitialReindex(indexedDocuments)) {
        return false;
      }
      boolean started = reindexer.start(null, SearchReindexService.DEFAULT_BATCH_SIZE).started();
      log.info(
          started
              ? "typesense is empty while postgres has data: started a reindex of all tenants"
              : "typesense is empty but a reindex of all tenants is already running");
      return started;
    } catch (RuntimeException e) {
      log.warn("start-up reindex check failed: {}", e.toString());
      return false;
    }
  }

  @Override
  public void stop() {
    running = false;
  }

  @Override
  public boolean isRunning() {
    return running;
  }
}
