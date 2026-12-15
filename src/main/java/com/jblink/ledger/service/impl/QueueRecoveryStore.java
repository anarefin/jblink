package com.jblink.ledger.service.impl;

import com.jblink.ledger.persistence.repository.ProcessedPredicate;
import com.jblink.ledger.persistence.repository.QueueRecoveryRepository;
import com.jblink.ledger.service.OverdueScheduledTransactions;
import com.jblink.ledger.service.model.OverdueScheduled;
import java.math.BigInteger;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The Postgres side of recovery, the sweeper and the pending quota (04 §5, §6; 07 §3), each call in
 * its own transaction. "Not yet processed" is the one rule of {@link ProcessedPredicate}: no
 * terminal child (APPLIED, INFLIGHT, REJECTED or VOID).
 */
@Service
@Transactional(readOnly = true)
public class QueueRecoveryStore implements OverdueScheduledTransactions {

  /** {@code meta_data} keys of the recovery bookkeeping (Jblink parity). */
  static final String ATTEMPTS = "recovery_attempts";

  static final String STATUS = "recovery_status";
  static final String LAST_ATTEMPT = "recovery_last_attempt";

  /**
   * A stuck QUEUED parent, as recovery needs it.
   *
   * @param metaData the stored {@code meta_data}, holding the recovery bookkeeping
   */
  public record StuckTransaction(
      String transactionId, BigInteger preciseAmount, Map<String, Object> metaData) {

    /** {@code meta_data.recovery_attempts}, 0 when absent or not a number. */
    public int attempts() {
      return metaData.get(ATTEMPTS) instanceof Number n ? n.intValue() : 0;
    }
  }

  private final QueueRecoveryRepository repository;

  public QueueRecoveryStore(QueueRecoveryRepository repository) {
    this.repository = repository;
  }

  /** QUEUED parents created before {@code cutoff} not yet processed, oldest first. */
  public List<StuckTransaction> findStuck(Instant cutoff, int limit) {
    return repository.findStuckQueued(cutoff, limit).stream()
        .map(t ->
            new StuckTransaction(
                t.getTransactionId(), t.getPreciseAmount(), new LinkedHashMap<>(t.getMetaData())))
        .toList();
  }

  @Override
  public List<OverdueScheduled> findOverdueScheduled(Instant cutoff, int limit) {
    return repository.findOverdueScheduled(cutoff, limit).stream()
        .map(row -> new OverdueScheduled((String) row[0], (String) row[1]))
        .toList();
  }

  /** Whether there are at least {@code limit} QUEUED rows not yet processed. */
  public boolean pendingReaches(int limit) {
    return repository.countPendingQueued(limit) >= limit;
  }

  /**
   * Records a recovery attempt on the parent's {@code meta_data} (a metadata-only update, which the
   * immutability trigger allows).
   */
  @Transactional
  public void recordAttempt(String transactionId, int attempts, String status, Instant at) {
    Map<String, Object> patch = new LinkedHashMap<>();
    patch.put(ATTEMPTS, attempts);
    patch.put(STATUS, status);
    patch.put(LAST_ATTEMPT, at.truncatedTo(ChronoUnit.SECONDS).toString());
    repository.mergeMetadata(transactionId, patch);
  }
}
