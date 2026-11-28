package com.jblink.ledger.service.impl;

import com.jblink.ledger.common.enums.TransactionStatus;
import com.jblink.ledger.common.exception.ConflictException;
import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.ResourceLockedException;
import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.common.util.RedisKeys;
import com.jblink.ledger.persistence.entity.LineageMappingRow;
import com.jblink.ledger.service.LineageProcessor;
import com.jblink.ledger.service.config.TransactionProperties;
import com.jblink.ledger.service.domain.Lineage;
import com.jblink.ledger.service.domain.LineageAllocation;
import com.jblink.ledger.service.lock.BalanceLocker;
import com.jblink.ledger.service.model.NewTransaction;
import com.jblink.ledger.service.outbox.OutboxDeferral;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * {@link LineageProcessor} (ticket 37; 08 §6), a port of Jblink {@code processLineage}, {@code
 * processLineageCredit} and {@code processLineageDebit}.
 *
 * <ol>
 *   <li>Waits (by deferring the event, which spends no attempt) while an older lineage event of the
 *       same tracked balance is undelivered, so credits are mirrored before the debits that spend
 *       them.
 *   <li>Holds the lineage lock of every identity involved, so two debits never allocate the same
 *       shadow funds.
 *   <li>Credit (a provider named, the destination tracked and the source not): ensures
 *       {@code @{provider}_{identity}_lineage} and {@code @{identity}_lineage}, upserts the mapping
 *       and posts {@code <ref>_shadow_<provider>} from shadow to aggregate. Unlike Jblink, a
 *       tracked source's provenance reaches a tracked destination only through the allocation's
 *       receives, never also through a credit for the named provider (which counted the money
 *       twice).
 *   <li>Debit (the source tracked): allocates what is not released yet over the providers' unspent
 *       shadow funds by the balance's strategy, posts {@code <ref>_release_<provider>} from
 *       aggregate to shadow, {@code <ref>_receive_<provider>} into a tracked destination's lineage,
 *       and records {@code JBLINK_FUND_ALLOCATION} on the original.
 * </ol>
 *
 * Every derived transaction goes through {@link TransactionApplier} like any other transfer, with a
 * reference derived from the original's and the server-owned {@code _shadow_for} naming it. A
 * repeated event finds the reference held by its own step and posts nothing again (CG-3, D-13); a
 * reference held by any other transaction fails the event loudly. Logs carry ids only.
 */
@Service
public class LineageProcessorImpl implements LineageProcessor {

  private static final Logger log = LoggerFactory.getLogger(LineageProcessorImpl.class);

  /**
   * An older lineage event of the same balance has not been delivered yet. A deferral: waiting
   * spends no attempt, and an older event that is parked ({@code failed}) no longer blocks (item
   * 14).
   */
  static final class EarlierLineagePending extends OutboxDeferral {
    private static final long serialVersionUID = 1L;

    EarlierLineagePending(String transactionId) {
      super(
          "an earlier lineage event of a balance of " + transactionId + " is pending; retry later");
    }
  }

  private final LineageStore store;
  private final TransactionPreparer preparer;
  private final IndicatorResolver indicators;
  private final TransactionApplier applier;
  private final BalanceLocker locker;
  private final TransactionProperties properties;
  private final LineageShadowFollower shadows;

  public LineageProcessorImpl(
      LineageStore store,
      TransactionPreparer preparer,
      IndicatorResolver indicators,
      TransactionApplier applier,
      BalanceLocker locker,
      TransactionProperties properties,
      LineageShadowFollower shadows) {
    this.shadows = shadows;
    this.store = store;
    this.preparer = preparer;
    this.indicators = indicators;
    this.applier = applier;
    this.locker = locker;
    this.properties = properties;
  }

  @Override
  public void process(long eventId, Map<String, Object> payload) {
    String tenant = TenantContext.require();
    // Ticket 38: an inflight parent's commit or void, followed by its shadows.
    if (Lineage.isShadowWork(text(payload, "lineage_type"))) {
      shadows.follow(eventId, payload);
      return;
    }
    String transactionId = text(payload, "transaction_id");
    Lineage.Type type = Lineage.Type.fromWire(text(payload, "lineage_type"));
    boolean inflight = Boolean.TRUE.equals(payload.get("inflight"));
    String provider = payload.get("provider") instanceof String p && !p.isBlank() ? p : null;

    LineageStore.Original original =
        store
            .transaction(transactionId)
            .orElseThrow(() ->
                new IllegalStateException("lineage transaction " + transactionId + " not found"));
    LineageStore.TrackedBalance source = balance(text(payload, "source_balance_id"));
    LineageStore.TrackedBalance destination = balance(text(payload, "destination_balance_id"));

    Set<String> watched = new LinkedHashSet<>();
    Set<String> identities = new TreeSet<>();
    for (LineageStore.TrackedBalance b : List.of(source, destination)) {
      if (b.tracked()) {
        watched.add(b.balanceId());
        identities.add(identity(b));
      }
    }
    if (store.hasEarlierUnfinished(eventId, watched)) {
      throw new EarlierLineagePending(transactionId);
    }

    try (BalanceLocker.Held held = lock(tenant, identities)) {
      // A tracked source passes on provenance only through its allocation (the receives below):
      // crediting the named provider as well would count the same money twice.
      if (type.credits() && provider != null && destination.tracked() && !source.tracked()) {
        credit(tenant, original, destination, provider, inflight);
      }
      if (type.debits() && source.tracked()) {
        debit(tenant, original, source, destination, inflight);
      }
    }
  }

  private void credit(
      String tenant,
      LineageStore.Original original,
      LineageStore.TrackedBalance destination,
      String provider,
      boolean inflight) {
    String identity = identity(destination);
    String shadow = resolve(Lineage.shadowIndicator(provider, identity), original);
    String aggregate = resolve(Lineage.aggregateIndicator(identity), original);
    store.upsertMapping(destination.balanceId(), provider, shadow, aggregate, identity);
    Map<String, Object> meta = new LinkedHashMap<>();
    meta.put(Lineage.SHADOW_FOR_KEY, original.transactionId());
    meta.put(Lineage.PROVIDER_META_KEY, provider);
    meta.put("_identity_id", identity);
    meta.put("_lineage_type", "credit");
    meta.put("_main_balance", destination.balanceId());
    post(
        tenant,
        original,
        Lineage.shadowReference(original.reference(), provider),
        "Shadow credit from " + provider,
        shadow,
        aggregate,
        original.preciseAmount(),
        true,
        inflight,
        meta);
  }

  private void debit(
      String tenant,
      LineageStore.Original original,
      LineageStore.TrackedBalance source,
      LineageStore.TrackedBalance destination,
      boolean inflight) {
    List<LineageMappingRow> mappings = store.mappings(source.balanceId());
    if (mappings.isEmpty()) {
      return;
    }
    String aggregate = resolve(Lineage.aggregateIndicator(identity(source)), original);

    // Releases already posted by an earlier attempt count; only the rest is allocated.
    Map<String, BigInteger> released = new LinkedHashMap<>();
    for (LineageMappingRow m : mappings) {
      store
          .postedStep(
              Lineage.releaseReference(original.reference(), m.provider()),
              original.transactionId())
          .ifPresent(amount -> released.put(m.provider(), amount));
    }
    BigInteger remaining =
        released.values().stream().reduce(original.preciseAmount(), BigInteger::subtract);

    Map<String, LineageMappingRow> byShadow = new LinkedHashMap<>();
    mappings.stream()
        .filter(m -> !released.containsKey(m.provider()))
        .forEach(m -> byShadow.put(m.shadowBalanceId(), m));
    Map<String, BigInteger> available = store.available(byShadow.keySet());
    List<LineageAllocation.Source> sources = new ArrayList<>();
    byShadow.forEach((shadow, m) ->
        sources.add(
            new LineageAllocation.Source(
                shadow, available.getOrDefault(shadow, BigInteger.ZERO), m.createdAt())));
    List<LineageAllocation.Allocation> allocations =
        remaining.signum() > 0
            ? LineageAllocation.allocate(sources, remaining, source.allocationStrategy())
            : List.of();

    Map<String, BigInteger> allocated = new LinkedHashMap<>(released);
    for (LineageAllocation.Allocation a : allocations) {
      LineageMappingRow m = byShadow.get(a.sourceId());
      if (m == null) {
        continue;
      }
      Map<String, Object> meta = new LinkedHashMap<>();
      meta.put(Lineage.SHADOW_FOR_KEY, original.transactionId());
      meta.put(Lineage.PROVIDER_META_KEY, m.provider());
      meta.put("_lineage_type", "release");
      meta.put("_main_balance", source.balanceId());
      meta.put("_allocation", source.allocationStrategy());
      post(
          tenant,
          original,
          Lineage.releaseReference(original.reference(), m.provider()),
          "Release " + m.provider() + " funds",
          aggregate,
          m.shadowBalanceId(),
          a.amount(),
          false,
          inflight,
          meta);
      allocated.put(m.provider(), a.amount());
    }
    if (remaining.compareTo(
            allocations.stream()
                .map(LineageAllocation.Allocation::amount)
                .reduce(BigInteger.ZERO, BigInteger::add))
        > 0) {
      log.warn(
          "lineage debit {} exceeds the funds tracked for {}; the rest is unallocated",
          original.transactionId(),
          source.balanceId());
    }

    if (destination.tracked()) {
      receive(tenant, original, source, destination, allocated, inflight);
    }
    if (!allocated.isEmpty()) {
      List<Map<String, Object>> recorded = new ArrayList<>();
      allocated.forEach((provider, amount) -> {
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("provider", provider);
        entry.put("amount", amount);
        recorded.add(entry);
      });
      // Decided from the posted releases, not from the key's presence: written whenever the
      // stored value differs from what was released (only the processor can write the key).
      if (!sameAllocation(original.metaData().get(Lineage.FUND_ALLOCATION_KEY), recorded)) {
        store.recordAllocation(original.transactionId(), recorded);
      }
    }
  }

  private void receive(
      String tenant,
      LineageStore.Original original,
      LineageStore.TrackedBalance source,
      LineageStore.TrackedBalance destination,
      Map<String, BigInteger> allocated,
      boolean inflight) {
    String identity = identity(destination);
    String aggregate = resolve(Lineage.aggregateIndicator(identity), original);
    allocated.forEach((provider, amount) -> {
      String shadow = resolve(Lineage.shadowIndicator(provider, identity), original);
      store.upsertMapping(destination.balanceId(), provider, shadow, aggregate, identity);
      Map<String, Object> meta = new LinkedHashMap<>();
      meta.put(Lineage.SHADOW_FOR_KEY, original.transactionId());
      meta.put(Lineage.PROVIDER_META_KEY, provider);
      meta.put("_lineage_type", "receive");
      meta.put("_main_balance", destination.balanceId());
      meta.put("_from_balance", source.balanceId());
      post(
          tenant,
          original,
          Lineage.receiveReference(original.reference(), provider),
          "Receive " + provider + " funds",
          shadow,
          aggregate,
          amount,
          true,
          inflight,
          meta);
    });
  }

  /** Posts one derived transaction; one whose reference is already taken was posted before. */
  private void post(
      String tenant,
      LineageStore.Original original,
      String reference,
      String description,
      String sourceId,
      String destinationId,
      BigInteger amount,
      boolean allowOverdraft,
      boolean inflight,
      Map<String, Object> meta) {
    NewTransaction request =
        new NewTransaction(
            null,
            amount,
            original.precision(),
            reference,
            description,
            original.currency(),
            sourceId,
            destinationId,
            allowOverdraft,
            BigDecimal.ZERO,
            inflight,
            false,
            true,
            null,
            null,
            null,
            null,
            Map.of());
    // The lineage keys are server-owned: the preparer strips them from requests, so they are
    // added to the prepared row.
    PreparedTransaction prepared =
        preparer
            .prepare(request, inflight ? TransactionStatus.INFLIGHT : TransactionStatus.APPLIED)
            .withMetaData(meta);
    try {
      applier.apply(tenant, prepared, TransactionApplier.Path.SYNC);
    } catch (ConflictException e) {
      if (e.code() != ErrorCode.TXN_DUPLICATE_REFERENCE) {
        throw e;
      }
      // Posted before only if the holder is this original's lineage step; otherwise this throws.
      if (store.postedStep(reference, original.transactionId()).isEmpty()) {
        throw e;
      }
    }
  }

  /** Whether the stored allocation lists the same providers and amounts in the same order. */
  static boolean sameAllocation(@Nullable Object stored, List<Map<String, Object>> computed) {
    if (!(stored instanceof List<?> list) || list.size() != computed.size()) {
      return false;
    }
    for (int i = 0; i < list.size(); i++) {
      if (!(list.get(i) instanceof Map<?, ?> entry)) {
        return false;
      }
      Map<String, Object> expected = computed.get(i);
      if (!String.valueOf(expected.get("provider")).equals(String.valueOf(entry.get("provider")))
          || !String.valueOf(expected.get("amount")).equals(String.valueOf(entry.get("amount")))) {
        return false;
      }
    }
    return true;
  }

  private String resolve(String indicator, LineageStore.Original original) {
    return indicators.resolve(indicator, original.currency(), original.precision());
  }

  private BalanceLocker.Held lock(String tenant, Set<String> identities) {
    List<String> keys = identities.stream().map(i -> RedisKeys.lineageLock(tenant, i)).toList();
    BalanceLocker.@Nullable Held held;
    try {
      held = locker.tryAcquire(keys, properties.lockWaitTimeout(), properties.lockDuration());
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new ResourceLockedException(
          ErrorCode.GEN_RESOURCE_LOCKED, "lineage lock interrupted", null, e);
    }
    if (held == null) {
      throw new ResourceLockedException(
          ErrorCode.GEN_RESOURCE_LOCKED, "lineage locks not acquired; retry later", null, null);
    }
    return held;
  }

  private LineageStore.TrackedBalance balance(String balanceId) {
    Optional<LineageStore.TrackedBalance> found = store.balance(balanceId);
    return found.orElseThrow(
        () -> new IllegalStateException("lineage balance " + balanceId + " not found"));
  }

  private static String identity(LineageStore.TrackedBalance balance) {
    String identity = balance.identityId();
    if (identity == null) {
      throw new IllegalStateException(
          "balance " + balance.balanceId() + " tracks fund lineage without an identity");
    }
    return identity;
  }

  private static String text(Map<String, Object> payload, String key) {
    if (payload.get(key) instanceof String s && !s.isEmpty()) {
      return s;
    }
    throw new IllegalArgumentException("LINEAGE payload has no " + key);
  }
}
