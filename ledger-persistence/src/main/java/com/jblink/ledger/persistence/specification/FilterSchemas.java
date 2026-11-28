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
   * {@code ledger.transactions} (Jblink {@code validation.go:70}): the virtual {@code balance_id}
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

  /**
   * {@code ledger.identity} (05 §13.2, Jblink {@code validation.go:70}). A tokenized field compares
   * against its stored token, never the plaintext.
   */
  public static final FilterSchema IDENTITIES =
      FilterSchema.builder("identities")
          .column("identity_id", ColumnType.TEXT)
          .column("first_name", ColumnType.TEXT)
          .column("last_name", ColumnType.TEXT)
          .column("other_names", ColumnType.TEXT)
          .column("gender", ColumnType.TEXT)
          .column("dob", ColumnType.TIMESTAMP)
          .column("email_address", ColumnType.TEXT)
          .column("phone_number", ColumnType.TEXT)
          .column("nationality", ColumnType.TEXT)
          .column("street", ColumnType.TEXT)
          .column("country", ColumnType.TEXT)
          .column("state", ColumnType.TEXT)
          .column("organization_name", ColumnType.TEXT)
          .column("category", ColumnType.TEXT)
          .column("identity_type", ColumnType.TEXT)
          .column("post_code", ColumnType.TEXT)
          .column("city", ColumnType.TEXT)
          .column("created_at", ColumnType.TIMESTAMP)
          .metaData("meta_data")
          .defaultSort("created_at")
          .tieBreaker("id")
          .build();

  /**
   * {@code ledger.accounts} (05 §13.2, Jblink {@code validation.go:70}); {@code ledger_id} compares
   * against the stored id, so the service translates {@code general_ledger_id} first.
   */
  public static final FilterSchema ACCOUNTS =
      FilterSchema.builder("accounts")
          .column("account_id", ColumnType.TEXT)
          .column("name", ColumnType.TEXT)
          .column("number", ColumnType.TEXT)
          .column("bank_name", ColumnType.TEXT)
          .column("currency", ColumnType.TEXT)
          .column("ledger_id", ColumnType.TEXT)
          .column("identity_id", ColumnType.TEXT)
          .column("balance_id", ColumnType.TEXT)
          .column("created_at", ColumnType.TIMESTAMP)
          .metaData("meta_data")
          .defaultSort("created_at")
          .tieBreaker("id")
          .build();

  private FilterSchemas() {}
}
