package com.jblink.ledger.service.impl;

import com.jblink.ledger.common.exception.ConflictException;
import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.ValidationException;
import com.jblink.ledger.service.config.TransactionProperties;
import com.jblink.ledger.service.domain.PreviewBalances;
import com.jblink.ledger.service.domain.QueuedDebitRule;
import com.jblink.ledger.service.metrics.LedgerMetrics;
import com.jblink.ledger.service.model.TransactionPreview;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Metrics;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * What every dry-run previewer shares (03 §10): the reads through {@link PreviewReader}, the replay
 * and reference checks, the queued-debit rule of the path a request would take (D-14), the
 * single-transfer projection and the metric {@code ledger.transaction.dry_run.total}.
 */
@Component
class PreviewSupport {

  static final String METRIC = "ledger.transaction.dry_run.total";

  final PreviewReader reader;
  private final boolean replayOff;
  private final MeterRegistry meters;

  PreviewSupport(
      PreviewReader reader,
      TransactionProperties properties,
      ObjectProvider<MeterRegistry> meters) {
    this.reader = reader;
    this.replayOff = !properties.idempotentReplay();
    this.meters = meters.getIfAvailable(() -> Metrics.globalRegistry);
  }

  boolean replayOff() {
    return replayOff;
  }

  /**
   * 03 §3.1: with replay on, a reference already stored answers by the match rule before anything
   * else; a match is a replay (nothing would move), a mismatch {@code TXN_IDEMPOTENCY_MISMATCH}.
   */
  boolean replayed(PreviewDraft d, String reference, byte[] fingerprint) {
    if (replayOff) {
      return false;
    }
    Optional<String> stored = reader.replayOf(reference, fingerprint);
    stored.ifPresent(d::replayedAs);
    return stored.isPresent();
  }

  void checkReference(String reference, @Nullable Set<String> seen) {
    if ((seen != null && seen.contains(reference)) || reader.referenceExists(reference)) {
      throw duplicateReference(reference);
    }
  }

  boolean subtractsQueued(PreparedTransaction p, boolean sync) {
    return sync
        ? QueuedDebitRule.applies(true, false, p.allowOverdraft(), p.overdraftLimit())
        : reader.workerSubtractsQueued(p);
  }

  static ConflictException duplicateReference(String reference) {
    return new ConflictException(
        ErrorCode.TXN_DUPLICATE_REFERENCE,
        "reference %s has already been used".formatted(reference));
  }

  /**
   * One transfer as {@code POST /transactions} or a bulk item runs it. Sync (03 §4): the reference
   * (replay off, or no replay as in bulk), then both balances, currency, precision, funds, and a
   * write whose sides are one row conflicts. Queued (03 §3 step 6, then the worker): both balances,
   * currency and precision at acceptance, the reference at the insert, then the worker's funds
   * check.
   *
   * @param seen references used earlier in the same batch, or {@code null}
   * @return the resolved source and destination
   */
  String[] single(
      PreviewBalances set,
      PreparedTransaction p,
      boolean sync,
      boolean bulkItem,
      @Nullable Set<String> seen) {
    boolean checkReference = bulkItem || replayOff;
    boolean subtract = subtractsQueued(p, sync);
    if (sync && checkReference) {
      checkReference(p.reference(), seen);
    }
    String source = reader.read(set, p.source(), p.currency(), PreviewBalances.SOURCE, subtract);
    String destination =
        reader.read(set, p.destination(), p.currency(), PreviewBalances.DESTINATION, subtract);
    if ((bulkItem || !sync) && source.equals(destination)) {
      throw new ValidationException(
          ErrorCode.TXN_VALIDATION_ERROR, SplitTransactionServiceImpl.SAME_BALANCE);
    }
    if (!sync) {
      set.check(source, p.currency(), p.precision());
      set.check(destination, p.currency(), p.precision());
      if (checkReference) {
        checkReference(p.reference(), seen);
      }
    }
    set.transfer(
        source,
        destination,
        p.preciseAmount(),
        p.inflight(),
        p.currency(),
        p.precision(),
        p.allowOverdraft(),
        p.overdraftLimit(),
        subtract,
        true);
    return new String[] {source, destination};
  }

  TransactionPreview count(String endpoint, TransactionPreview preview) {
    count(endpoint, preview.wouldApply());
    return preview;
  }

  void count(String endpoint, boolean wouldApply) {
    LedgerMetrics.counter(
            meters, METRIC, "endpoint", endpoint, "would_apply", wouldApply ? "true" : "false")
        .increment();
  }
}
