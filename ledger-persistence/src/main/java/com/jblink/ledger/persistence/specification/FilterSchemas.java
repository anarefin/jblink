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

  /**
   * {@code ledger.balances}: {@code balance_id, ledger_id, identity_id, indicator, currency}, the
   * six amount columns (numeric comparisons), {@code created_at, meta_data}.
   */
  public static final FilterSchema BALANCES =
      FilterSchema.builder("balances")
          .column("balance_id", ColumnType.TEXT)
          .column("ledger_id", ColumnType.TEXT)
          .column("identity_id", ColumnType.TEXT)
          .column("indicator", ColumnType.TEXT)
          .column("currency", ColumnType.TEXT)
          .column("balance", ColumnType.NUMERIC)
          .column("credit_balance", ColumnType.NUMERIC)
          .column("debit_balance", ColumnType.NUMERIC)
          .column("inflight_balance", ColumnType.NUMERIC)
          .column("inflight_credit_balance", ColumnType.NUMERIC)
          .column("inflight_debit_balance", ColumnType.NUMERIC)
          .column("created_at", ColumnType.TIMESTAMP)
          .metaData("meta_data")
          .defaultSort("created_at")
          .tieBreaker("id")
          .build();

  private FilterSchemas() {}
}
