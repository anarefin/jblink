package com.jblink.ledger.integration.search;

import java.util.List;
import java.util.Map;

/**
 * Reads the current Typesense documents of one collection from Postgres, under the bound tenant (08
 * §4: the indexer never trusts a snapshot). Register one bean per collection (ledgers, balances,
 * identities, reconciliations, transactions); an {@code INDEX} event of a collection without a
 * source completes without indexing.
 */
public interface SearchDocumentSource {

  String collection();

  /**
   * The documents to upsert for {@code id}: none when the row is gone. A {@code refresh} may also
   * return the rows a metadata update changed with it (a transaction's legs).
   */
  List<Map<String, Object>> load(String id, boolean refresh);
}
