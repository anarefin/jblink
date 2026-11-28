package com.jblink.ledger.service;

import com.jblink.ledger.service.model.BulkInflightItem;
import com.jblink.ledger.service.model.BulkPreview;
import com.jblink.ledger.service.model.InflightAction;
import com.jblink.ledger.service.model.InflightActionRequest;
import com.jblink.ledger.service.model.NewBulkTransaction;
import com.jblink.ledger.service.model.NewSplitTransaction;
import com.jblink.ledger.service.model.NewTransaction;
import com.jblink.ledger.service.model.RefundRequest;
import com.jblink.ledger.service.model.TransactionPreview;
import java.util.List;

/**
 * Dry runs of the bound tenant (03 §10; Jblink {@code transaction_dryrun*.go}): each method runs
 * the checks of the real path it previews, in its order, against in-memory projected balances, and
 * writes no transaction, balance or outbox row, takes no lock, enqueues nothing and reserves no
 * reference or idempotency key. A failure the ledger's state decides (funds, currency, precision,
 * distribution, a used reference, a settled hold) is answered as data: {@code would_apply=false}
 * with the code a real call would return.
 *
 * <p>As in Jblink ({@code transaction_dryrun_parity_test.go}), what a real call refuses before it
 * reaches the ledger is refused the same way here: a malformed request is 400, and an unknown
 * target transaction or balance is 404 with the real code, so a dry run and a real call agree.
 */
public interface DryRunService {

  /** {@code POST /transactions} with {@code dry_run} (not a split). */
  TransactionPreview transaction(NewTransaction request);

  /** {@code POST /transactions} with {@code dry_run}, a split (03 §5). */
  TransactionPreview split(NewSplitTransaction request);

  /** {@code POST /refund-transaction/{id}} with {@code dry_run} (03 §8). */
  TransactionPreview refund(RefundRequest request);

  /** {@code PUT /transactions/inflight/{id}} with {@code dry_run} (03 §7). */
  TransactionPreview inflight(InflightActionRequest request);

  /** {@code POST /transactions/bulk} with {@code dry_run} (03 §11). */
  BulkPreview bulk(NewBulkTransaction request);

  /** {@code POST /transactions/inflight/bulk/{commit|void}} with {@code dry_run} (IF-12). */
  BulkPreview bulkInflight(InflightAction action, List<BulkInflightItem> items, boolean skipQueue);
}
