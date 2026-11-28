package com.jblink.ledger.service.impl;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.LedgerException;
import com.jblink.ledger.service.InflightService;
import com.jblink.ledger.service.domain.Lineage;
import com.jblink.ledger.service.domain.ShadowCommitSplit;
import com.jblink.ledger.service.model.InflightAction;
import com.jblink.ledger.service.model.InflightActionRequest;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * The {@code shadow_commit} and {@code shadow_void} work of {@link LineageProcessorImpl} (ticket
 * 38; 08 §6), a port of Jblink {@code commitShadowTransactions} and {@code voidShadowTransactions}:
 * the INFLIGHT shadows of a committed or voided inflight parent, found by their server-owned {@code
 * _shadow_for}, are committed or voided through {@link InflightService} like any hold.
 *
 * <ul>
 *   <li>A commit is shared by {@link ShadowCommitSplit} (releases by the debit's strategy, receives
 *       as their provider's release, the credit shadow by the committed amount); the commit that
 *       settles the rest of the parent commits every shadow's rest. A void voids what every shadow
 *       still holds.
 *   <li>Each shadow's child has the reference {@code <action id>_<shadow id>}: a repeat finds it
 *       written (matched on {@code parent_transaction}) and skips it, and shares are computed
 *       without this action's own children, so a repeat computes the same shares (CG-3). A
 *       reference held by any other row fails the event loudly.
 *   <li>While the parent's own lineage event is undelivered its shadows may not exist yet: the
 *       event fails, to be retried, rather than complete with nothing to follow.
 * </ul>
 */
@Component
public class LineageShadowFollower {

  private static final Logger log = LoggerFactory.getLogger(LineageShadowFollower.class);

  private final LineageStore store;
  private final InflightService inflight;

  public LineageShadowFollower(LineageStore store, InflightService inflight) {
    this.store = store;
    this.inflight = inflight;
  }

  /**
   * Follows the parent's commit or void named by {@code payload}.
   *
   * @throws LineageProcessorImpl.EarlierLineagePending the parent's shadows may not exist yet
   */
  void follow(long eventId, Map<String, Object> payload) {
    String parentId = text(payload, "transaction_id");
    String type = text(payload, "lineage_type");
    String actionId = text(payload, "commit_id");
    Set<String> balances = new LinkedHashSet<>();
    for (String key : List.of("source_balance_id", "destination_balance_id")) {
      if (payload.get(key) instanceof String s
          && !s.isEmpty()
          && store.balance(s).filter(LineageStore.TrackedBalance::tracked).isPresent()) {
        balances.add(s);
      }
    }
    if (store.lineageParked(parentId)) {
      // A counted failure, not a deferral: the parent's shadows will never be posted (item 14).
      throw new IllegalStateException(
          "the lineage event of " + parentId + " is parked; its shadows cannot follow");
    }
    if (store.lineageUndelivered(parentId) || store.hasEarlierUnfinished(eventId, balances)) {
      throw new LineageProcessorImpl.EarlierLineagePending(parentId);
    }
    List<LineageStore.InflightShadow> shadows = store.inflightShadows(parentId, actionId);
    if (Lineage.SHADOW_VOID.equals(type)) {
      for (LineageStore.InflightShadow s : shadows) {
        if (s.remaining().signum() > 0) {
          act(s, InflightAction.VOID, null, actionId);
        }
      }
      log.info("lineage shadows of {} voided ({} shadows)", parentId, shadows.size());
      return;
    }
    List<BigInteger> remaining =
        shadows.stream().map(LineageStore.InflightShadow::remaining).toList();
    List<BigInteger> shares =
        Boolean.TRUE.equals(payload.get("final"))
            ? remaining
            : ShadowCommitSplit.split(
                shadows.stream()
                    .map(s ->
                        new ShadowCommitSplit.Shadow(s.lineageType(), s.provider(), s.allocation()))
                    .toList(),
                remaining,
                amount(payload));
    List<String> committed = new ArrayList<>();
    for (int i = 0; i < shadows.size(); i++) {
      if (shares.get(i).signum() > 0
          && act(shadows.get(i), InflightAction.COMMIT, shares.get(i), actionId)) {
        committed.add(shadows.get(i).transactionId());
      }
    }
    log.info(
        "lineage shadows of {} committed ({} of {})", parentId, committed.size(), shadows.size());
  }

  /** One shadow's commit or void; {@code false} when it was written before or is already final. */
  private boolean act(
      LineageStore.InflightShadow shadow,
      InflightAction action,
      @org.jspecify.annotations.Nullable BigInteger amount,
      String actionId) {
    String reference = Lineage.shadowActionReference(actionId, shadow.transactionId());
    if (store.shadowActionWritten(reference, shadow.transactionId())) {
      return false;
    }
    try {
      inflight.act(
          new InflightActionRequest(shadow.transactionId(), action, null, amount, reference, true));
      return true;
    } catch (LedgerException e) {
      if (e.code() == ErrorCode.TXN_DUPLICATE_REFERENCE) {
        // Written concurrently by this action, or taken by another row (which throws).
        store.shadowActionWritten(reference, shadow.transactionId());
        return false;
      }
      if (e.code() == ErrorCode.TXN_ALREADY_COMMITTED
          || e.code() == ErrorCode.TXN_ALREADY_VOIDED
          || e.code() == ErrorCode.TXN_NOT_INFLIGHT) {
        return false;
      }
      throw e;
    }
  }

  private static BigInteger amount(Map<String, Object> payload) {
    Object value = payload.get("precise_amount");
    if (value instanceof BigInteger i) {
      return i;
    }
    if (value instanceof Number || value instanceof String) {
      return new java.math.BigDecimal(String.valueOf(value)).toBigIntegerExact();
    }
    throw new IllegalArgumentException("LINEAGE payload has no precise_amount");
  }

  private static String text(Map<String, Object> payload, String key) {
    if (payload.get(key) instanceof String s && !s.isEmpty()) {
      return s;
    }
    throw new IllegalArgumentException("LINEAGE payload has no " + key);
  }
}
