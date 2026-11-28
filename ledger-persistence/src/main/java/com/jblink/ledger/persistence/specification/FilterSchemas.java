package com.jblink.ledger.persistence.specification;

/**
 * The registered entity whitelists (05 §13.2). Identities and accounts add theirs here with their
 * tickets.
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

  /**
   * {@code ledger.transactions} (Blnk {@code validation.go:70}): the virtual {@code balance_id}
   * ({@code source} or {@code destination}) and {@code indicator} (the indicator of either side's
   * balance); {@code amount} is in major units.
   */
  public static final FilterSchema TRANSACTIONS =
      FilterSchema.builder("transactions")
          .column("transaction_id", ColumnType.TEXT)
          .column("parent_transaction", ColumnType.TEXT)
          .column("amount", ColumnType.NUMERIC)
          .column("currency", ColumnType.TEXT)
          .column("source", ColumnType.TEXT)
          .column("destination", ColumnType.TEXT)
          .anyOf("balance_id", ColumnType.TEXT, "source", "destination")
          .column("reference", ColumnType.TEXT)
          .column("status", ColumnType.TEXT)
          .column("created_at", ColumnType.TIMESTAMP)
          .column("effective_date", ColumnType.TIMESTAMP)
          .lookup(
              "indicator",
              ColumnType.TEXT,
              "ledger",
              "balances",
              "balance_id",
              "indicator",
              "source",
              "destination")
          .column("description", ColumnType.TEXT)
          .column("precision", ColumnType.NUMERIC)
          .metaData("meta_data")
          .defaultSort("created_at")
          .tieBreaker("id")
          .build();

  private FilterSchemas() {}
}
