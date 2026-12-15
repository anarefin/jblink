package com.jblink.ledger.service.impl;

import com.jblink.ledger.service.DryRunService;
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
import org.springframework.stereotype.Service;

/**
 * The dry-run engine (03 §10; Jblink {@code transaction_dryrun.go}, {@code _bulk.go}, {@code
 * _inflight.go}): one previewer per endpoint ({@link TransactionPreviewer}, {@link SplitPreviewer},
 * {@link RefundPreviewer}, {@link InflightPreviewer}, {@link BulkPreviewer}, {@link
 * BulkInflightPreviewer}). Each replays the real path's checks, in the real path's order, against a
 * {@link com.jblink.ledger.service.domain.PreviewBalances} working set read through {@link
 * PreviewReader}, and reuses the real path's own code ({@link TransactionPreparer}, {@link
 * SplitLegs}, {@link com.jblink.ledger.service.domain.Refunds}, {@link InflightLegs}, {@link
 * InflightServiceImpl#settleEachNow}, {@link
 * com.jblink.ledger.service.domain.InflightSettlement#settleAmount}, {@link
 * com.jblink.ledger.service.domain.FundsCheck}) so the projection cannot drift from enforcement.
 * Not {@code @Transactional}: every read runs in its own read-only transaction, and nothing is ever
 * written, locked or enqueued. The funds check subtracts queued debits by the rule of the path the
 * request would take (D-14): always on the sync path, and on the worker path only under {@code
 * enable-queued-checks}.
 */
@Service
public class DryRunServiceImpl implements DryRunService {

  private final TransactionPreviewer transactions;
  private final SplitPreviewer splits;
  private final RefundPreviewer refunds;
  private final InflightPreviewer inflight;
  private final BulkPreviewer bulk;
  private final BulkInflightPreviewer bulkInflight;

  DryRunServiceImpl(
      TransactionPreviewer transactions,
      SplitPreviewer splits,
      RefundPreviewer refunds,
      InflightPreviewer inflight,
      BulkPreviewer bulk,
      BulkInflightPreviewer bulkInflight) {
    this.transactions = transactions;
    this.splits = splits;
    this.refunds = refunds;
    this.inflight = inflight;
    this.bulk = bulk;
    this.bulkInflight = bulkInflight;
  }

  @Override
  public TransactionPreview transaction(NewTransaction request) {
    return transactions.preview(request);
  }

  @Override
  public TransactionPreview split(NewSplitTransaction request) {
    return splits.preview(request);
  }

  @Override
  public TransactionPreview refund(RefundRequest request) {
    return refunds.preview(request);
  }

  @Override
  public TransactionPreview inflight(InflightActionRequest request) {
    return inflight.preview(request);
  }

  @Override
  public BulkPreview bulk(NewBulkTransaction request) {
    return bulk.preview(request);
  }

  @Override
  public BulkPreview bulkInflight(
      InflightAction action, List<BulkInflightItem> items, boolean skipQueue) {
    return bulkInflight.preview(action, items, skipQueue);
  }
}
