package com.jblink.ledger.service.impl;

import com.jblink.ledger.common.enums.TransactionStatus;
import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.LedgerException;
import com.jblink.ledger.common.exception.UnauthorizedException;
import com.jblink.ledger.common.exception.ValidationException;
import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.common.util.IdGenerator;
import com.jblink.ledger.common.util.Money;
import com.jblink.ledger.service.SplitTransactionService;
import com.jblink.ledger.service.config.TransactionProperties;
import com.jblink.ledger.service.domain.SplitAllocation;
import com.jblink.ledger.service.domain.SplitAllocation.Leg;
import com.jblink.ledger.service.domain.SplitAllocation.Share;
import com.jblink.ledger.service.domain.SplitFingerprint;
import com.jblink.ledger.service.domain.TransactionHash;
import com.jblink.ledger.service.metrics.LedgerMetrics;
import com.jblink.ledger.service.model.Distribution;
import com.jblink.ledger.service.model.NewSplitTransaction;
import com.jblink.ledger.service.model.NewTransaction;
import com.jblink.ledger.service.model.SplitTransaction;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Metrics;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.slf4j.MDC;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

/**
 * Sync splits (03 §3 step 7, §5): prepares the original like any transaction, allocates the legs
 * with {@link SplitAllocation}, then applies each leg in order exactly as {@link
 * TransactionServiceImpl} applies a single transaction (indicators, locks, reference, currency,
 * precision and funds checks). Not {@code @Transactional}, for the same reason. A failing leg stops
 * the split with its own error; the legs before it stay applied, as in Blnk (ticket 23 adds atomic
 * rollback).
 */
@Service
public class SplitTransactionServiceImpl implements SplitTransactionService {

  static final String SAME_BALANCE = "source and destination cannot be the same balance";

  private final TransactionPreparer preparer;
  private final IndicatorResolver indicators;
  private final TransactionApplier applier;
  private final IdGenerator ids;
  private final TransactionReplays replays;
  private final boolean idempotentReplay;
  private final MeterRegistry meters;

  public SplitTransactionServiceImpl(
      TransactionPreparer preparer,
      IndicatorResolver indicators,
      TransactionApplier applier,
      IdGenerator ids,
      TransactionReplays replays,
      TransactionProperties properties,
      ObjectProvider<MeterRegistry> meters) {
    this.preparer = preparer;
    this.indicators = indicators;
    this.applier = applier;
    this.ids = ids;
    this.replays = replays;
    this.idempotentReplay = properties.idempotentReplay();
    this.meters = meters.getIfAvailable(() -> Metrics.globalRegistry);
  }

  @Override
  public SplitTransaction record(NewSplitTransaction request) {
    String tenant = tenant();
    long started = System.nanoTime();
    try {
      NewTransaction base = request.transaction();
      requireAvailableMode(base);
      PreparedTransaction original = preparer.prepare(base, TransactionStatus.APPLIED);
      MDC.put(TransactionServiceImpl.MDC_TRANSACTION_ID, original.transactionId());
      boolean onSources = !request.sources().isEmpty();
      List<Distribution> side = onSources ? request.sources() : request.destinations();
      if (idempotentReplay) {
        // 03 §3.1: a row already carrying the bare reference answers by the match rule. A sync
        // split never stores one, so its own retry fails on <ref>_1 instead.
        byte[] fingerprint =
            SplitFingerprint.of(request, original.preciseAmount(), original.precision());
        var replayed = replays.find(base.reference(), fingerprint, base.skipQueue());
        if (replayed.isPresent()) {
          return new SplitTransaction(
              replayed.get().transaction(), request.sources(), request.destinations(), true);
        }
      }

      List<Leg> legs =
          SplitAllocation.legs(
              original.preciseAmount(),
              side.stream()
                  .map(d -> new Share(d.identifier(), d.distribution(), d.preciseDistribution()))
                  .toList(),
              original.precision());
      Map<String, String> legIds = new HashMap<>();
      List<PreparedTransaction> prepared = new ArrayList<>();
      for (int i = 0; i < legs.size(); i++) {
        PreparedTransaction leg = leg(original, legs.get(i), i + 1, onSources);
        legIds.put(legs.get(i).identifier(), leg.transactionId());
        prepared.add(leg);
      }

      for (PreparedTransaction leg : prepared) {
        // 03 §4 step 11: a zero-amount leg on the direct path is dropped, not persisted.
        if (leg.preciseAmount().signum() == 0) {
          continue;
        }
        String source = indicators.resolve(leg.source(), leg.currency(), leg.precision());
        String destination = indicators.resolve(leg.destination(), leg.currency(), leg.precision());
        if (source.equals(destination)) {
          throw new ValidationException(ErrorCode.TXN_VALIDATION_ERROR, SAME_BALANCE);
        }
        applier.apply(tenant, leg.between(source, destination), TransactionApplier.Path.SYNC);
        LedgerMetrics.counter(
                meters, TransactionServiceImpl.TOTAL_METRIC, "status", leg.status().name())
            .increment();
      }

      List<Distribution> written =
          side.stream()
              .map(d -> d.withTransactionId(legIds.getOrDefault(d.identifier(), "")))
              .toList();
      return new SplitTransaction(
          TransactionRows.toModel(TransactionRows.toEntity(original), true),
          onSources ? written : List.of(),
          onSources ? List.of() : written,
          false);
    } catch (LedgerException e) {
      LedgerMetrics.counter(
              meters, TransactionServiceImpl.REJECTED_METRIC, "reason", e.code().name())
          .increment();
      throw e;
    } finally {
      LedgerMetrics.timer(meters, TransactionServiceImpl.DURATION_METRIC, "path", "direct")
          .record(System.nanoTime() - started, TimeUnit.NANOSECONDS);
      MDC.remove(TransactionServiceImpl.MDC_TRANSACTION_ID);
    }
  }

  /**
   * Blnk {@code SplitTransactionPrecise}: a copy of the original with a new id, the leg amount,
   * {@code parent_transaction} = the original and the split side set to the identifier. As in Blnk,
   * the hash is taken before the reference and the split side change. The reference is {@code
   * <ref>_<n>} (03 §1).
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

  /**
   * Queued splits (legs {@code <ref>_n}, each with its own {@code _q} copy) arrive with ticket 14
   * and holds with ticket 20; refuse them until then.
   */
  private static void requireAvailableMode(NewTransaction request) {
    if (!request.skipQueue()) {
      throw new ValidationException(
          ErrorCode.TXN_VALIDATION_ERROR,
          "queued split transactions are not available yet; send skip_queue: true");
    }
    if (request.inflight()) {
      throw new ValidationException(
          ErrorCode.TXN_VALIDATION_ERROR, "inflight transactions are not available yet");
    }
  }

  private static String tenant() {
    return TenantContext.current()
        .orElseThrow(
            () -> new UnauthorizedException(ErrorCode.AUTH_MISSING_PRINCIPAL, "no tenant bound"));
  }
}
