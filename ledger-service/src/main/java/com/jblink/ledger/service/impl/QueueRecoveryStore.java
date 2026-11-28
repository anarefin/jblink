package com.jblink.ledger.service.impl;

import com.jblink.ledger.persistence.entity.TransactionEntity;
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
 * The Postgres side of recovery, the sweeper and the tenant quota (04 §5, §6; 07 §3), each call in
 * its own transaction of the bound tenant (RLS).
 */
@Service
@Transactional(readOnly = true)
public class QueueRecoveryStore implements OverdueScheduledTransactions {

  /** {@code meta_data} keys of the recovery bookkeeping (Blnk parity). */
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

  /** QUEUED parents created before {@code cutoff} with no child, oldest first. */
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
        .filter(t -> t.getSource() != null)
        .map(QueueRecoveryStore::overdue)
        .toList();
  }

  /** Whether the tenant has at least {@code limit} QUEUED rows with no child. */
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

  private static OverdueScheduled overdue(TransactionEntity t) {
    String source = t.getSource();
    if (source == null) {
      throw new IllegalStateException("filtered");
    }
    return new OverdueScheduled(t.getTransactionId(), source);
  }
}
