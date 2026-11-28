package com.jblink.ledger.integration.search;

import com.jblink.ledger.common.util.RedisKeys;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;

/**
 * Creates or patches the Typesense collections at start-up (08 §4; Jblink {@code
 * EnsureCollectionsExist} + {@code MigrateTypeSenseSchema}), on the leader only: the instance that
 * takes {@code ledger:lock:job:search-schema}. It runs on its own thread so start-up never waits
 * for Typesense, with up to {@code schema-attempts} tries and an exponential backoff from {@code
 * schema-retry-backoff}. It also creates the search-only parent of the scoped search keys.
 */
public class SearchSchemaBootstrap implements SmartLifecycle {

  private static final Logger log = LoggerFactory.getLogger(SearchSchemaBootstrap.class);

  private final TypesenseClient client;
  private final RedissonClient redisson;
  private final SearchProperties properties;
  private final String parentKey;
  private final CompletableFuture<Boolean> done = new CompletableFuture<>();
  private volatile boolean running;

  public SearchSchemaBootstrap(
      TypesenseClient client, RedissonClient redisson, SearchProperties properties) {
    this.client = client;
    this.redisson = redisson;
    this.properties = properties;
    this.parentKey = ScopedSearchKeys.searchKeyValue(properties.typesense().apiKey());
  }

  /**
   * Completes with whether this instance migrated the collections (false: not leader, or gave up).
   */
  public CompletableFuture<Boolean> completion() {
    return done;
  }

  @Override
  public synchronized void start() {
    if (running) {
      return;
    }
    running = true;
    Thread.ofVirtual().name("search-schema").start(() -> done.complete(runAsLeader()));
  }

  @Override
  public void stop() {
    running = false;
  }

  @Override
  public boolean isRunning() {
    return running;
  }

  public boolean runAsLeader() {
    RLock lock = redisson.getLock(RedisKeys.Global.searchSchemaLock());
    try {
      if (!lock.tryLock(0, TimeUnit.MILLISECONDS)) {
        log.info("another instance migrates the typesense collections");
        return false;
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return false;
    } catch (RuntimeException e) {
      log.warn("search schema leader election failed: {}", e.toString());
      return false;
    }
    try {
      return migrateWithRetries();
    } finally {
      try {
        if (lock.isHeldByCurrentThread()) {
          lock.unlock();
        }
      } catch (RuntimeException e) {
        log.debug("search schema lock already released: {}", e.toString());
      }
    }
  }

  private boolean migrateWithRetries() {
    Duration wait = properties.schemaRetryBackoff();
    for (int attempt = 1; attempt <= properties.schemaAttempts(); attempt++) {
      try {
        migrate();
        log.info("typesense collections are up to date");
        return true;
      } catch (RuntimeException e) {
        log.warn(
            "typesense schema migration attempt {}/{} failed: {}",
            attempt,
            properties.schemaAttempts(),
            e.getMessage());
      }
      if (attempt == properties.schemaAttempts() || !running) {
        break;
      }
      try {
        Thread.sleep(wait);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        return false;
      }
      wait = wait.multipliedBy(2);
    }
    log.error("typesense collections could not be migrated; search indexing will retry later");
    return false;
  }

  /** Creates every missing collection and patches existing ones (Jblink schema migration). */
  void migrate() {
    for (String collection : SearchSchemas.CREATION_ORDER) {
      Optional<Map<String, Object>> current = client.retrieveCollection(collection);
      if (current.isEmpty()) {
        client.createCollection(SearchSchemas.schema(collection));
        continue;
      }
      @SuppressWarnings("unchecked")
      List<Map<String, Object>> fields =
          (List<Map<String, Object>>) current.get().getOrDefault("fields", List.of());
      List<Map<String, Object>> changes = SearchSchemas.migrationFields(collection, fields);
      if (!changes.isEmpty()) {
        client.updateCollection(collection, changes);
        log.info("patched typesense collection {} ({} field changes)", collection, changes.size());
      }
    }
    client.ensureSearchKey(parentKey);
  }
}
