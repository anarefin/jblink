package com.jblink.ledger.service.impl;

import com.jblink.ledger.common.exception.LedgerException;
import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.service.model.BulkInflightItem;
import com.jblink.ledger.service.model.BulkPreview;
import com.jblink.ledger.service.model.InflightAction;
import com.jblink.ledger.service.model.InflightActionRequest;
import com.jblink.ledger.service.model.TransactionPreview;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * The dry run of {@code POST /transactions/inflight/bulk/{commit,void}} (03 §7 IF-12, §10): each
 * item is previewed independently by {@link InflightPreviewer}; a repeated id is a note.
 */
@Component
class BulkInflightPreviewer {

  static final String BULK_INFLIGHT_NOTE =
      "items are settled concurrently, so each is projected independently against current"
          + " balances";

  private final InflightPreviewer inflight;
  private final PreviewSupport support;

  BulkInflightPreviewer(InflightPreviewer inflight, PreviewSupport support) {
    this.inflight = inflight;
    this.support = support;
  }

  BulkPreview preview(InflightAction action, List<BulkInflightItem> items, boolean skipQueue) {
    String tenant = TenantContext.require();
    List<String> notes = new ArrayList<>(List.of(BULK_INFLIGHT_NOTE));
    Set<String> ids = new HashSet<>();
    Set<String> repeated = new LinkedHashSet<>();
    for (BulkInflightItem item : items) {
      if (!ids.add(item.transactionId())) {
        repeated.add(item.transactionId());
      }
    }
    if (!repeated.isEmpty()) {
      notes.add(
          ("transaction id appears more than once in this batch (%s); the occurrences settle the"
                  + " same hold, so only one of them can succeed and which one is not determined")
              .formatted(String.join(", ", repeated)));
    }
    List<TransactionPreview> results = new ArrayList<>(items.size());
    boolean wouldApply = true;
    for (BulkInflightItem item : items) {
      InflightActionRequest one =
          new InflightActionRequest(
              item.transactionId(), action, item.amount(), item.preciseAmount(), null, skipQueue);
      TransactionPreview result;
      try {
        result = inflight.project(tenant, one);
      } catch (LedgerException e) {
        PreviewDraft d = new PreviewDraft();
        d.operation = action.wire();
        d.reject(e);
        result = d.build();
      }
      wouldApply &= result.wouldApply();
      results.add(result);
    }
    support.count("bulk_inflight", wouldApply);
    return new BulkPreview(wouldApply, false, false, results, List.of(), notes);
  }
}
