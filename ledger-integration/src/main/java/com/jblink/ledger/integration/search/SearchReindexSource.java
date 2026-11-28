package com.jblink.ledger.integration.search;

import java.util.List;
import java.util.Map;

/**
 * Pages through every row of one collection for a reindex (08 §4), reading through the services
 * under the bound tenant, so RLS confines it to that tenant. Register one bean per collection;
 * reconciliations (ticket 36) add theirs.
 */
public interface SearchReindexSource {

  String collection();

  /** How many rows the bound tenant has. */
  long count();

  /** The Typesense documents of up to {@code limit} rows from {@code offset}, in a stable order. */
  List<Map<String, Object>> page(int offset, int limit);
}
