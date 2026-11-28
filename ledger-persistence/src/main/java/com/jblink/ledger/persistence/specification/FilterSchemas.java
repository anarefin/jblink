package com.jblink.ledger.persistence.specification;

/**
 * The registered entity whitelists (05 §13.2). Balances, transactions, identities and accounts add
 * theirs here with their tickets.
 */
public final class FilterSchemas {

  /** {@code ledger.ledgers}: {@code ledger_id, name, created_at, meta_data}. */
  public static final FilterSchema LEDGERS =
      FilterSchema.builder("ledgers")
          .column("ledger_id", ColumnType.TEXT)
          .column("name", ColumnType.TEXT)
          .column("created_at", ColumnType.TIMESTAMP)
          .metaData("meta_data")
          .defaultSort("created_at")
          .tieBreaker("id")
          .build();

  private FilterSchemas() {}
}
