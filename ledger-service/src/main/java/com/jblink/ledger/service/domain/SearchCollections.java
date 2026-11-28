package com.jblink.ledger.service.domain;

import java.util.List;
import java.util.Optional;

/**
 * The Typesense collections (08 §4): one shared collection per entity type, each document carrying
 * its tenant in {@code tenant_id} (07 §3). The order of {@link #ALL} is the dependency order of a
 * batch import: a transaction's balances are indexed before the transaction (D-2, Blnk {@code
 * IndexBatch}).
 */
public final class SearchCollections {

  public static final String LEDGERS = "ledgers";
  public static final String BALANCES = "balances";
  public static final String IDENTITIES = "identities";
  public static final String TRANSACTIONS = "transactions";
  public static final String RECONCILIATIONS = "reconciliations";

  /** Every collection, in import order. */
  public static final List<String> ALL =
      List.of(LEDGERS, BALANCES, IDENTITIES, TRANSACTIONS, RECONCILIATIONS);

  private SearchCollections() {}

  public static boolean isKnown(String collection) {
    return ALL.contains(collection);
  }

  /** The import rank of {@code collection}: lower is imported first. */
  public static int rank(String collection) {
    int i = ALL.indexOf(collection);
    return i < 0 ? ALL.size() : i;
  }

  /**
   * The collection of a {@code MetadataUpdated} entity name: ledger, balance, transaction, identity
   * or reconciliation.
   */
  public static Optional<String> forEntity(String entity) {
    return switch (entity) {
      case "ledger" -> Optional.of(LEDGERS);
      case "balance" -> Optional.of(BALANCES);
      case "transaction" -> Optional.of(TRANSACTIONS);
      case "identity" -> Optional.of(IDENTITIES);
      case "reconciliation" -> Optional.of(RECONCILIATIONS);
      default -> Optional.empty();
    };
  }
}
