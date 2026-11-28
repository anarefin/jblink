package com.jblink.ledger.service.model;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * One search-index task (08 §4, Jblink {@code IndexTask}): the {@code INDEX} outbox payload and the
 * {@code ledger:q:index} stream entry. It names documents only; the indexer re-reads every one from
 * Postgres under {@code tenantId} before upserting, so a late or repeated task never writes a stale
 * snapshot.
 *
 * @param mode {@link Mode#UPSERT} for a create or change, {@link Mode#REFRESH} for a metadata
 *     update (deduplicated per tenant, collection and id)
 * @param dependencies documents indexed before this one, such as a transaction's balances
 * @param attempt failed indexing attempts so far; backpressure retries do not count
 */
public record IndexTask(
    String tenantId,
    String collection,
    String documentId,
    Mode mode,
    List<DocumentRef> dependencies,
    int attempt) {

  public static final String TENANT_ID = "tenant_id";
  public static final String COLLECTION = "collection";
  public static final String DOCUMENT_ID = "document_id";
  public static final String MODE = "mode";
  public static final String DEPENDENCIES = "dependencies";
  public static final String ATTEMPT = "attempt";

  public enum Mode {
    UPSERT,
    REFRESH
  }

  /** A document of one collection. */
  public record DocumentRef(String collection, String id) {

    String encode() {
      return collection + ":" + id;
    }

    static DocumentRef decode(String value) {
      int colon = value.indexOf(':');
      if (colon <= 0 || colon == value.length() - 1) {
        throw new IllegalArgumentException("malformed dependency " + value);
      }
      return new DocumentRef(value.substring(0, colon), value.substring(colon + 1));
    }
  }

  public IndexTask {
    dependencies = List.copyOf(dependencies);
  }

  /** This task one failed attempt later. */
  public IndexTask nextAttempt() {
    return new IndexTask(tenantId, collection, documentId, mode, dependencies, attempt + 1);
  }

  /** The outbox payload: every field but the tenant, which the outbox row carries. */
  public Map<String, Object> toPayload() {
    Map<String, Object> payload = new LinkedHashMap<>(toFields());
    payload.remove(TENANT_ID);
    return payload;
  }

  /** The task as flat string fields: the Redis Stream entry. */
  public Map<String, String> toFields() {
    Map<String, String> fields = new LinkedHashMap<>();
    fields.put(TENANT_ID, tenantId);
    fields.put(COLLECTION, collection);
    fields.put(DOCUMENT_ID, documentId);
    fields.put(MODE, mode.name().toLowerCase(Locale.ROOT));
    fields.put(
        DEPENDENCIES, String.join(",", dependencies.stream().map(DocumentRef::encode).toList()));
    fields.put(ATTEMPT, Integer.toString(attempt));
    return fields;
  }

  /**
   * Reads a task from {@link #toFields()} output, or from an outbox payload plus {@code tenantId}.
   *
   * @throws IllegalArgumentException when a required field is missing or malformed
   */
  public static IndexTask fromFields(String tenantId, Map<String, ?> fields) {
    try {
      Object deps = fields.get(DEPENDENCIES);
      List<DocumentRef> dependencies = new ArrayList<>();
      if (deps != null && !deps.toString().isBlank()) {
        for (String d : deps.toString().split(",", -1)) {
          dependencies.add(DocumentRef.decode(d));
        }
      }
      Object attempt = fields.get(ATTEMPT);
      return new IndexTask(
          tenantId,
          required(fields, COLLECTION),
          required(fields, DOCUMENT_ID),
          Mode.valueOf(required(fields, MODE).toUpperCase(Locale.ROOT)),
          dependencies,
          attempt == null ? 0 : Integer.parseInt(attempt.toString()));
    } catch (RuntimeException e) {
      throw new IllegalArgumentException("malformed index task: " + e.getMessage(), e);
    }
  }

  /** {@link #fromFields(String, Map)} with the tenant taken from the fields. */
  public static IndexTask fromFields(Map<String, ?> fields) {
    return fromFields(required(fields, TENANT_ID), fields);
  }

  private static String required(Map<String, ?> fields, String key) {
    Object value = fields.get(key);
    if (value == null || value.toString().isBlank()) {
      throw new IllegalArgumentException("missing " + key);
    }
    return value.toString();
  }
}
