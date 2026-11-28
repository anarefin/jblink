package com.jblink.ledger.service.impl;

import com.jblink.ledger.common.exception.LedgerException;
import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.service.domain.BalanceAmounts;
import com.jblink.ledger.service.domain.PreviewBalances;
import com.jblink.ledger.service.model.BulkPreview;
import com.jblink.ledger.service.model.NewBulkTransaction;
import com.jblink.ledger.service.model.NewSplitTransaction;
import com.jblink.ledger.service.model.NewTransaction;
import com.jblink.ledger.service.model.TransactionPreview;
import com.jblink.ledger.service.model.TransactionPreview.BalanceProjection;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * The dry run of {@code POST /transactions/bulk} (03 §10, §11): {@code cumulative} when every item
 * runs synchronously (one working set, stopping at the first failing item), otherwise each item
 * projected independently. Items are the real path's ({@link BulkTransactionServiceImpl#item}), and
 * a split item is projected leg by leg by {@link SplitPreviewer}.
 */
@Component
class BulkPreviewer {

  static final String BULK_INDEPENDENT_NOTE =
      "items are queued and applied by the partition workers, so each item is projected"
          + " independently against current balances";
  static final String BULK_ATOMIC_NOTE =
      "an atomic batch compensates on failure by refunding applied items and voiding inflight"
          + " ones rather than rolling them back";
  static final String BULK_ASYNC_NOTE =
      "run_async is ignored in a dry run; the projection is returned immediately";

  private final TransactionPreparer preparer;
  private final SplitPreviewer splits;
  private final PreviewSupport support;

  BulkPreviewer(TransactionPreparer preparer, SplitPreviewer splits, PreviewSupport support) {
    this.preparer = preparer;
    this.splits = splits;
    this.support = support;
  }

  BulkPreview preview(NewBulkTransaction request) {
    TenantContext.require();
    List<NewTransaction> items = request.transactions();
    boolean cumulative = items.stream().allMatch(t -> t.skipQueue() || request.skipQueue());
    List<String> notes = new ArrayList<>();
    if (!cumulative) {
      notes.add(BULK_INDEPENDENT_NOTE);
    }
    if (request.atomic()) {
      notes.add(BULK_ATOMIC_NOTE);
    }
    if (request.runAsync()) {
      notes.add(BULK_ASYNC_NOTE);
    }
    PreviewBalances shared = new PreviewBalances();
    Set<String> seen = new HashSet<>();
    List<TransactionPreview> results = new ArrayList<>(items.size());
    boolean wouldApply = true;
    Integer stoppedAt = null;
    for (int i = 0; i < items.size(); i++) {
      NewTransaction item = BulkTransactionServiceImpl.item(items.get(i), i, request);
      PreviewDraft d = PreviewDraft.of(item);
      if (stoppedAt != null) {
        d.wouldApply = false;
        d.notes.add("not attempted: a real batch stops at transactions[%d]".formatted(stoppedAt));
        results.add(d.build());
        continue;
      }
      PreviewBalances set = cumulative ? shared : new PreviewBalances();
      NewSplitTransaction split = request.split(i);
      try {
        PreparedTransaction p = preparer.prepare(item, PreviewDraft.finalStatus(item.inflight()));
        d.amounts(p.preciseAmount(), p.precision());
        Map<String, BalanceAmounts> before = cumulative ? set.amountsById() : Map.of();
        if (split != null) {
          // A split item is recorded one item per leg (03 §11 as built), as the split path does.
          splits.project(
              d, set, p, new NewSplitTransaction(item, split.sources(), split.destinations()));
          if (cumulative) {
            d.balances = step(set, before, touched(set, before));
            if (!d.wouldApply) {
              stoppedAt = i;
            }
          }
        } else {
          String[] pair = support.single(set, p, item.skipQueue(), true, seen);
          d.balances = cumulative ? step(set, before, pair) : set.projections();
        }
      } catch (LedgerException e) {
        d.reject(e);
        d.balances = cumulative ? List.of() : set.unchanged();
        if (cumulative) {
          stoppedAt = i;
        }
      }
      seen.add(item.reference());
      wouldApply &= d.wouldApply;
      results.add(d.build());
    }
    if (stoppedAt != null && request.atomic()) {
      notes.add(
          "transactions[%d] fails, so the %d item(s) before it are refunded or voided (atomic)"
              .formatted(stoppedAt, stoppedAt));
    } else if (stoppedAt != null) {
      notes.add(
          "transactions[%d] fails, so a real batch stops there; the %d item(s) before it stay"
                  .formatted(stoppedAt, stoppedAt)
              + " applied");
    }
    support.count("bulk", wouldApply);
    return new BulkPreview(
        wouldApply,
        cumulative,
        request.atomic(),
        results,
        cumulative ? shared.projections() : List.of(),
        notes);
  }

  /** The balances whose amounts changed since {@code before}. */
  private static String[] touched(PreviewBalances set, Map<String, BalanceAmounts> before) {
    return set.amountsById().entrySet().stream()
        .filter(e -> !e.getValue().equals(before.get(e.getKey())))
        .map(Map.Entry::getKey)
        .toArray(String[]::new);
  }

  /** One cumulative item's balances, from the batch's state before it to after it. */
  private static List<BalanceProjection> step(
      PreviewBalances set, Map<String, BalanceAmounts> before, String[] ids) {
    List<BalanceProjection> out = new ArrayList<>(ids.length);
    for (String id : new LinkedHashSet<>(List.of(ids))) {
      BalanceProjection now = set.projection(id);
      BalanceAmounts was = before.get(id);
      out.add(
          new BalanceProjection(
              now.balanceId(),
              now.role(),
              now.currency(),
              now.virtual(),
              was == null ? now.current() : was,
              now.resulting(),
              now.queuedDebit()));
    }
    return out;
  }
}
