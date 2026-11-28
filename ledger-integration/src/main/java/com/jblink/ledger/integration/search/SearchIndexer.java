package com.jblink.ledger.integration.search;

import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.service.SearchIndexing;
import com.jblink.ledger.service.domain.SearchCollections;
import com.jblink.ledger.service.model.IndexTask;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Indexes a batch of {@link IndexTask}s (08 §4; Jblink {@code ProcessIndexTask}, {@code
 * ProcessIndexBatch}). Each task's documents, dependencies first, are re-read from Postgres under
 * the task's tenant at this moment, so the newest committed state wins whatever order tasks arrive
 * in. The batch's documents are deduplicated and imported with {@code action=upsert} one collection
 * at a time in {@link SearchCollections#ALL} order, so every balance lands before the transactions
 * that name it.
 *
 * <p>A Typesense 503, an {@code OUT_OF_MEMORY} answer, a missing collection or an unreachable
 * server makes the whole batch {@linkplain Result#backpressure() backpressure}: nothing is failed
 * and the caller retries it later. Any other refusal fails only the tasks whose documents were
 * refused.
 */
public class SearchIndexer {

  private static final Logger log = LoggerFactory.getLogger(SearchIndexer.class);

  private final Map<String, SearchDocumentSource> sources = new HashMap<>();
  private final DocumentImporter importer;
  private final DocumentDeleter deleter;

  public SearchIndexer(
      List<SearchDocumentSource> sources, DocumentImporter importer, DocumentDeleter deleter) {
    for (SearchDocumentSource s : sources) {
      if (this.sources.putIfAbsent(s.collection(), s) != null) {
        throw new IllegalStateException("two search document sources for " + s.collection());
      }
    }
    this.importer = importer;
    this.deleter = deleter;
  }

  /**
   * The outcome of one batch.
   *
   * @param failed task index to the reason it failed; empty when all succeeded
   */
  public record Result(
      boolean backpressure, @Nullable TypesenseException cause, Map<Integer, String> failed) {

    static Result backpressure(TypesenseException cause) {
      return new Result(true, cause, Map.of());
    }
  }

  private record Doc(String collection, String id) {}

  /** This indexer as the queue's {@link SearchIndexing} port. */
  public SearchIndexing asPort() {
    return tasks -> {
      Result r = index(tasks);
      TypesenseException cause = r.cause();
      return new SearchIndexing.Result(
          r.backpressure(),
          cause != null && cause.isBackpressure(),
          cause == null ? null : cause.getMessage(),
          r.failed());
    };
  }

  public Result index(List<IndexTask> tasks) {
    Map<Doc, Map<String, Object>> docs = new LinkedHashMap<>();
    Map<Doc, Set<Integer>> owners = new HashMap<>();
    Map<Integer, String> failed = new LinkedHashMap<>();
    List<Integer> gone = new ArrayList<>();
    for (int i = 0; i < tasks.size(); i++) {
      IndexTask task = tasks.get(i);
      try {
        Loaded loaded = load(task);
        if (loaded.primaryGone()) {
          gone.add(i);
        }
        for (Map.Entry<String, Map<String, Object>> d : loaded.docs()) {
          Doc key = new Doc(d.getKey(), String.valueOf(d.getValue().get("id")));
          docs.put(key, d.getValue());
          owners.computeIfAbsent(key, k -> new LinkedHashSet<>()).add(i);
        }
      } catch (RuntimeException e) {
        failed.put(i, "re-read failed: " + e.getClass().getSimpleName());
      }
    }

    Map<String, List<Doc>> byCollection = new LinkedHashMap<>();
    docs.keySet().stream()
        .sorted(Comparator.comparingInt(d -> SearchCollections.rank(d.collection())))
        .forEach(d -> byCollection.computeIfAbsent(d.collection(), c -> new ArrayList<>()).add(d));
    for (Map.Entry<String, List<Doc>> c : byCollection.entrySet()) {
      List<Doc> keys = c.getValue();
      List<Map<String, Object>> results;
      try {
        results = importer.importUpsert(c.getKey(), keys.stream().map(docs::get).toList());
      } catch (TypesenseException e) {
        // A missing collection means the start-up migration has not run yet: wait for it too.
        if (e.isBackpressure() || e.isTransport() || e.status() == 404) {
          return Result.backpressure(e);
        }
        for (Doc d : keys) {
          owners
              .getOrDefault(d, Set.of())
              .forEach(i -> failed.putIfAbsent(i, "import refused: " + e.status()));
        }
        continue;
      }
      for (int j = 0; j < keys.size(); j++) {
        Map<String, Object> r = j < results.size() ? results.get(j) : Map.of();
        if (Boolean.TRUE.equals(r.get("success"))) {
          continue;
        }
        String error = String.valueOf(r.getOrDefault("error", "no result"));
        if (TypesenseException.isOutOfMemory(error)) {
          return Result.backpressure(new TypesenseException(422, error));
        }
        Doc d = keys.get(j);
        log.warn("typesense refused {} document {}: {}", d.collection(), d.id(), error);
        owners.getOrDefault(d, Set.of()).forEach(i -> failed.putIfAbsent(i, "document refused"));
      }
    }
    // A primary row that is gone (a deleted identity) leaves the index too, for its tenant only.
    for (int i : gone) {
      IndexTask task = tasks.get(i);
      try {
        deleter.deleteForTenant(task.collection(), task.documentId(), task.tenantId());
      } catch (TypesenseException e) {
        if (e.isBackpressure() || e.isTransport()) {
          return Result.backpressure(e);
        }
        if (e.status() != 404) {
          failed.putIfAbsent(i, "delete refused: " + e.status());
        }
      }
    }
    return new Result(false, null, failed);
  }

  private record Loaded(List<Map.Entry<String, Map<String, Object>>> docs, boolean primaryGone) {}

  /** The task's documents (collection, document), dependencies first, read under its tenant. */
  private Loaded load(IndexTask task) {
    return TenantContext.callAs(
        task.tenantId(),
        () -> {
          List<Map.Entry<String, Map<String, Object>>> out = new ArrayList<>();
          for (IndexTask.DocumentRef dep : task.dependencies()) {
            read(dep.collection(), dep.id(), false, out);
          }
          int before = out.size();
          boolean known =
              read(
                  task.collection(), task.documentId(), task.mode() == IndexTask.Mode.REFRESH, out);
          return new Loaded(out, known && out.size() == before);
        });
  }

  /** Adds the documents of {@code id}; false when the collection has no source yet. */
  private boolean read(
      String collection,
      String id,
      boolean refresh,
      List<Map.Entry<String, Map<String, Object>>> out) {
    SearchDocumentSource source = sources.get(collection);
    if (source == null) {
      log.debug("no search document source for {} yet; skipping {}", collection, id);
      return false;
    }
    for (Map<String, Object> doc : source.load(id, refresh)) {
      out.add(Map.entry(collection, doc));
    }
    return true;
  }
}
