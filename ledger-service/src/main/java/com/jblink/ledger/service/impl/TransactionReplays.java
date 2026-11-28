package com.jblink.ledger.service.impl;

import com.jblink.ledger.common.exception.IdempotencyMismatchException;
import com.jblink.ledger.persistence.entity.TransactionEntity;
import com.jblink.ledger.persistence.repository.TransactionRepository;
import com.jblink.ledger.service.domain.RequestFingerprint;
import com.jblink.ledger.service.metrics.LedgerMetrics;
import com.jblink.ledger.service.model.RecordedTransaction;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Metrics;
import java.util.Optional;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The idempotent-replay answer for a {@code POST /transactions} reference (03 §3.1, TE-2a/b, D-13).
 * It only reads, in its own database transaction: before indicator resolution or any write, and
 * again after a write lost the {@code uq_txn_reference} race (CG-2) and rolled back.
 */
@Service
@Transactional(readOnly = true)
public class TransactionReplays {

  static final String METRIC = "ledger.transaction.idempotent_replay.total";

  private final TransactionRepository transactions;
  private final MeterRegistry meters;

  public TransactionReplays(
      TransactionRepository transactions, ObjectProvider<MeterRegistry> meters) {
    this.transactions = transactions;
    this.meters = meters.getIfAvailable(() -> Metrics.globalRegistry);
  }

  /**
   * The stored row for {@code reference}, if any, answered by the match rule.
   *
   * @param skipQueue the request flag, which is not stored; it matched when the fingerprint did
   * @return empty when the reference is unused
   * @throws IdempotencyMismatchException when the stored fingerprint differs or is missing
   */
  public Optional<RecordedTransaction> find(
      String reference, byte[] fingerprint, boolean skipQueue) {
    return transactions.findByReference(reference).map(row -> answer(row, fingerprint, skipQueue));
  }

  private RecordedTransaction answer(TransactionEntity row, byte[] fingerprint, boolean skipQueue) {
    if (!RequestFingerprint.matches(row.getRequestFingerprint(), fingerprint)) {
      LedgerMetrics.counter(meters, METRIC, "outcome", "mismatch").increment();
      throw new IdempotencyMismatchException(row.getTransactionId(), row.getReference());
    }
    LedgerMetrics.counter(meters, METRIC, "outcome", "replayed").increment();
    return RecordedTransaction.replayed(TransactionRows.toModel(row, skipQueue));
  }
}
