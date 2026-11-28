package com.jblink.ledger.integration.search;

import java.util.List;
import java.util.Map;

/** Batch import with {@code action=upsert} into one collection (08 §4). */
@FunctionalInterface
public interface DocumentImporter {

  /**
   * Upserts {@code docs} into {@code collection}; returns one result per document, in order, each
   * with {@code success} and, on failure, {@code error}.
   *
   * @throws TypesenseException when the request as a whole fails
   */
  List<Map<String, Object>> importUpsert(String collection, List<Map<String, Object>> docs);
}
