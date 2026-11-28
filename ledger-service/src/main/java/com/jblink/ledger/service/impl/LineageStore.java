package com.jblink.ledger.service.impl;

import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.persistence.entity.BalanceEntity;
import com.jblink.ledger.persistence.entity.LineageMappingRow;
import com.jblink.ledger.persistence.entity.TransactionEntity;
import com.jblink.ledger.persistence.repository.BalanceRepository;
import com.jblink.ledger.persistence.repository.InflightRepository;
import com.jblink.ledger.persistence.repository.LineageRepository;
import com.jblink.ledger.persistence.repository.MetadataRepository;
import com.jblink.ledger.persistence.repository.TransactionRepository;
import com.jblink.ledger.service.domain.Lineage;
import com.jblink.ledger.service.model.MetadataUpdated;
import java.math.BigInteger;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The database side of {@link LineageProcessorImpl} (ticket 37), each call its own short
 * transaction under the bound tenant. The processor posts its derived transactions through {@link
 * TransactionApplier}, which commits on its own, so this bean never spans one.
 */
@Service
@Transactional
public class LineageStore {

  /** The original transaction as the processor needs it. */
  record Original(
      String transactionId,
      String reference,
      BigInteger preciseAmount,
      long precision,
      String currency,
      Map<String, Object> metaData) {}

  /** A tracked balance as the processor needs it. */
  record TrackedBalance(
      String balanceId,
      boolean tracked,
      @org.jspecify.annotations.Nullable String identityId,
      String allocationStrategy) {}

  private final TransactionRepository transactions;
  private final BalanceRepository balances;
  private final LineageRepository lineage;
  private final MetadataRepository metadata;
  private final ApplicationEventPublisher events;
  private final InflightRepository inflight;

  public LineageStore(
      TransactionRepository transactions,
      BalanceRepository balances,
      LineageRepository lineage,
      MetadataRepository metadata,
      ApplicationEventPublisher events,
      InflightRepository inflight) {
    this.inflight = inflight;
    this.transactions = transactions;
    this.balances = balances;
    this.lineage = lineage;
    this.metadata = metadata;
    this.events = events;
  }

  @Transactional(readOnly = true)
  public Optional<Original> transaction(String transactionId) {
    return transactions.findByTransactionId(transactionId).map(LineageStore::original);
  }

  @Transactional(readOnly = true)
  public Optional<TrackedBalance> balance(String balanceId) {
    return balances
        .findByBalanceId(balanceId)
        .map(b ->
            new TrackedBalance(
                b.getBalanceId(),
                b.isTrackFundLineage(),
                b.getIdentityId(),
                b.getAllocationStrategy()));
  }

  /**
   * {@code debit_balance − credit_balance − inflight_credit_balance} of each shadow balance: what
   * is still unspent and not held by an inflight release (ticket 38), so two holds never allocate
   * the same funds.
   */
  @Transactional(readOnly = true)
  public Map<String, BigInteger> available(Collection<String> shadowBalanceIds) {
    Map<String, BigInteger> result = new LinkedHashMap<>();
    for (String id : shadowBalanceIds) {
      balances.findByBalanceId(id).ifPresent(b -> result.put(id, available(b)));
    }
    return result;
  }

  /** A lineage step's reference is held by a transaction that is not that step. */
  static final class ReferenceTaken extends IllegalStateException {
    private static final long serialVersionUID = 1L;

    ReferenceTaken(String reference, String originalId) {
      super(
          "reference "
              + reference
              + " is held by a transaction that is not lineage of "
              + originalId);
    }
  }

  /**
   * The {@code precise_amount} of the lineage step {@code reference} of {@code originalId}, if it
   * was posted. Only a row whose server-owned {@code _shadow_for} names the original counts.
   *
   * @throws ReferenceTaken another transaction holds the reference
   */
  @Transactional(readOnly = true)
  public Optional<BigInteger> postedStep(String reference, String originalId) {
    Optional<TransactionEntity> found = transactions.findByReference(reference);
    if (found.isEmpty()) {
      return Optional.empty();
    }
    if (!originalId.equals(found.get().getMetaData().get(Lineage.SHADOW_FOR_KEY))) {
      throw new ReferenceTaken(reference, originalId);
    }
    return Optional.of(found.get().getPreciseAmount());
  }

  /**
   * Records {@code allocation} as {@code JBLINK_FUND_ALLOCATION} on the original (and, as every
   * transaction metadata update does, its child rows), bypassing the client-key stripping, and
   * publishes {@code transaction.metadata.updated}.
   */
  public void recordAllocation(String transactionId, List<Map<String, Object>> allocation) {
    Map<String, Object> patch = Map.of(Lineage.FUND_ALLOCATION_KEY, allocation);
    Map<String, Map<String, Object>> rows = metadata.mergeTransaction(transactionId, patch);
    events.publishEvent(
        new MetadataUpdated(
            TenantContext.require(),
            "transaction",
            transactionId,
            patch,
            rows.getOrDefault(transactionId, patch)));
  }

  @Transactional(readOnly = true)
  public List<LineageMappingRow> mappings(String balanceId) {
    return lineage.mappings(balanceId);
  }

  public void upsertMapping(
      String balanceId,
      String provider,
      String shadowBalanceId,
      String aggregateBalanceId,
      String identityId) {
    lineage.upsertMapping(balanceId, provider, shadowBalanceId, aggregateBalanceId, identityId);
  }

  /** Whether an older lineage event of any of {@code balanceIds} is still undelivered. */
  @Transactional(readOnly = true)
  public boolean hasEarlierUnfinished(long eventId, Collection<String> balanceIds) {
    for (String id : balanceIds) {
      if (lineage.hasEarlierUnfinished(eventId, id)) {
        return true;
      }
    }
    return false;
  }

  private static BigInteger available(BalanceEntity shadow) {
    return shadow
        .getDebitBalance()
        .subtract(shadow.getCreditBalance())
        .subtract(shadow.getInflightCreditBalance());
  }

  /**
   * An inflight shadow of a parent (ticket 38) as the shadow follower needs it.
   *
   * @param committedByOthers what children other than this action's own already committed
   */
  record InflightShadow(
      String transactionId,
      BigInteger preciseAmount,
      String lineageType,
      String provider,
      String allocation,
      boolean voided,
      BigInteger committedByOthers) {

    BigInteger remaining() {
      return voided
          ? BigInteger.ZERO
          : preciseAmount.subtract(committedByOthers).max(BigInteger.ZERO);
    }
  }

  /**
   * The INFLIGHT shadows of {@code parentId} (found by {@code _shadow_for}), each with what it
   * still holds apart from the child {@code actionId} gives it, so a repeat of one action computes
   * the same shares.
   */
  @Transactional(readOnly = true)
  public List<InflightShadow> inflightShadows(String parentId, String actionId) {
    return lineage.inflightShadows(parentId).stream()
        .map(t -> {
          Map<String, Object> meta = t.getMetaData();
          return new InflightShadow(
              t.getTransactionId(),
              t.getPreciseAmount(),
              String.valueOf(meta.getOrDefault("_lineage_type", "")),
              String.valueOf(meta.getOrDefault(Lineage.PROVIDER_META_KEY, "")),
              String.valueOf(meta.getOrDefault("_allocation", "")),
              inflight.voided(t.getTransactionId()),
              lineage.committedExcept(
                  t.getTransactionId(),
                  Lineage.shadowActionReference(actionId, t.getTransactionId())));
        })
        .toList();
  }

  /**
   * Whether the parent's own lineage event (dedup key = its id) is stored and still on its way:
   * pending or processing. Its shadows may not exist yet.
   */
  @Transactional(readOnly = true)
  public boolean lineageUndelivered(String transactionId) {
    return lineage
        .eventStatus(transactionId)
        .filter(s -> "pending".equals(s) || "processing".equals(s))
        .isPresent();
  }

  /** Whether the parent's own lineage event was parked {@code failed}: it will never deliver. */
  @Transactional(readOnly = true)
  public boolean lineageParked(String transactionId) {
    return lineage.eventStatus(transactionId).filter("failed"::equals).isPresent();
  }

  /** The reference of a shadow's commit or void is held by a row that is not that child. */
  static final class StepTaken extends IllegalStateException {
    private static final long serialVersionUID = 1L;

    StepTaken(String reference, String shadowId) {
      super(
          "reference "
              + reference
              + " is held by a transaction that is not a child of "
              + shadowId);
    }
  }

  /**
   * Whether the commit or void of {@code shadowId} under {@code reference} was written; matched on
   * the server-set {@code parent_transaction} only.
   *
   * @throws StepTaken another transaction holds the reference
   */
  @Transactional(readOnly = true)
  public boolean shadowActionWritten(String reference, String shadowId) {
    Optional<TransactionEntity> found = transactions.findByReference(reference);
    if (found.isEmpty()) {
      return false;
    }
    if (!shadowId.equals(found.get().getParentTransaction())) {
      throw new StepTaken(reference, shadowId);
    }
    return true;
  }

  private static Original original(TransactionEntity t) {
    return new Original(
        t.getTransactionId(),
        t.getReference(),
        t.getPreciseAmount(),
        t.getPrecision(),
        t.getCurrency(),
        t.getMetaData());
  }
}
