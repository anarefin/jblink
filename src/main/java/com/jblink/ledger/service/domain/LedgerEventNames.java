package com.jblink.ledger.service.domain;

import com.jblink.ledger.common.enums.TransactionStatus;
import java.util.Locale;
import org.jspecify.annotations.Nullable;

/**
 * The ledger event catalogue: the upstream product's event names (08 §1), kept for the {@code
 * ledger_events} log of jledger ticket 10. Transaction events follow the row's status (Jblink
 * {@code getEventFromStatus}, {@code webhooks.go:49}).
 */
public final class LedgerEventNames {

  public static final String TRANSACTION_PREFIX = "transaction.";
  public static final String TRANSACTION_UNKNOWN = "transaction.unknown";
  public static final String BALANCE_CREATED = "balance.created";
  public static final String LEDGER_CREATED = "ledger.created";
  public static final String METADATA_UPDATED_SUFFIX = ".metadata.updated";
  public static final String BALANCE_MONITOR = "balance.monitor";

  /** Jledger 17: an EOD run whose integrity check passed. */
  public static final String EOD_COMPLETED = "ledger.eod.completed";

  /** Jledger 17: an EOD run whose integrity check failed. */
  public static final String EOD_INTEGRITY_FAILED = "ledger.eod.integrity_failed";

  /** Jledger 12 (D-112.1): a self-reconciliation run found balances that drifted. */
  public static final String SELF_RECON_DRIFT = "ledger.self_recon.drift";

  /** Jledger 12 (D-112.1): a self-reconciliation run found every balance matching. */
  public static final String SELF_RECON_COMPLETED = "ledger.self_recon.completed";

  private LedgerEventNames() {}

  /** {@code transaction.<status>}, or {@code transaction.unknown} without a status. */
  public static String forStatus(@Nullable TransactionStatus status) {
    return status == null
        ? TRANSACTION_UNKNOWN
        : TRANSACTION_PREFIX + status.name().toLowerCase(Locale.ROOT);
  }

  /** {@code <entity>.metadata.updated}, the entity in its singular form ({@code ledger}). */
  public static String metadataUpdated(String entity) {
    return entity + METADATA_UPDATED_SUFFIX;
  }
}
