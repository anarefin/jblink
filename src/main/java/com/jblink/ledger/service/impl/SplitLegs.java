package com.jblink.ledger.service.impl;

import com.jblink.ledger.common.util.IdGenerator;
import com.jblink.ledger.common.util.Money;
import com.jblink.ledger.service.domain.SplitAllocation;
import com.jblink.ledger.service.domain.SplitAllocation.Leg;
import com.jblink.ledger.service.domain.SplitAllocation.Share;
import com.jblink.ledger.service.domain.TransactionHash;
import com.jblink.ledger.service.model.Distribution;
import com.jblink.ledger.service.model.NewSplitTransaction;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * The legs of a split (03 §3 step 7, §5; Jblink {@code SplitTransactionPrecise}): the allocation by
 * {@link SplitAllocation}, then one row per leg. Shared by {@code POST /transactions} and the split
 * items of {@code POST /transactions/bulk}.
 */
@Component
public class SplitLegs {

  private final IdGenerator ids;

  public SplitLegs(IdGenerator ids) {
    this.ids = ids;
  }

  /** The allocation of {@code original}'s precise amount over the split side of {@code request}. */
  public static List<Leg> allocate(PreparedTransaction original, NewSplitTransaction request) {
    return SplitAllocation.legs(
        original.preciseAmount(),
        side(request).stream()
            .map(d -> new Share(d.identifier(), d.distribution(), d.preciseDistribution()))
            .toList(),
        original.precision());
  }

  /** The distributions on the split side. */
  public static List<Distribution> side(NewSplitTransaction request) {
    return onSources(request) ? request.sources() : request.destinations();
  }

  public static boolean onSources(NewSplitTransaction request) {
    return !request.sources().isEmpty();
  }

  /** One row per leg of {@code original}, in allocation order. */
  public List<PreparedTransaction> rows(PreparedTransaction original, NewSplitTransaction request) {
    List<Leg> legs = allocate(original, request);
    boolean onSources = onSources(request);
    List<PreparedTransaction> rows = new ArrayList<>(legs.size());
    for (int i = 0; i < legs.size(); i++) {
      rows.add(leg(original, legs.get(i), i + 1, onSources));
    }
    return rows;
  }

  /**
   * Jblink {@code SplitTransactionPrecise}: a copy of the original with a new id, the leg amount,
   * {@code parent_transaction} = the original and the split side set to the identifier. As in
   * Jblink, the hash is taken before the reference and the split side change. The reference is
   * {@code <ref>_<n>} (03 §1).
   */
  private PreparedTransaction leg(PreparedTransaction o, Leg leg, int n, boolean onSources) {
    BigDecimal amount = Money.amount(leg.amount(), o.precision());
    return new PreparedTransaction(
        ids.next("txn"),
        o.transactionId(),
        o.reference() + "_" + n,
        amount,
        leg.amount(),
        o.precision(),
        o.currency(),
        o.description(),
        onSources ? leg.identifier() : o.source(),
        onSources ? o.destination() : leg.identifier(),
        o.allowOverdraft(),
        o.overdraftLimit(),
        o.inflight(),
        o.atomic(),
        o.skipQueue(),
        o.status(),
        TransactionHash.of(amount, o.reference(), o.currency(), o.source(), o.destination()),
        o.createdAt(),
        o.effectiveDate(),
        o.scheduledFor(),
        o.inflightExpiryDate(),
        o.inflightCommitDate(),
        o.metaData());
  }
}
