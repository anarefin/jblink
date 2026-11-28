package com.jblink.ledger.service.impl;

import com.jblink.ledger.persistence.entity.TransactionEntity;
import com.jblink.ledger.persistence.repository.CoalescingRepository;
import java.util.List;
import java.util.Objects;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 04 §3.5 step 2 in a read-only transaction of the bound tenant (Jblink {@code
 * buildQueuedCoalescingBatch}): the leader's QUEUED siblings, trying the scopes same pair, same
 * source, then same destination, and keeping the first that finds any. Siblings share the leader's
 * currency and are not atomic, scheduled or split legs. They are only candidates: the batch
 * re-checks them under the lock.
 */
@Service
@Transactional(readOnly = true)
public class QueuedBatchReader {

  /**
   * The siblings found and the scope that found them; empty siblings when none did.
   *
   * @param scope {@code pair}, {@code source} or {@code destination}
   */
  public record Candidates(String scope, List<TransactionEntity> siblings) {}

  private final CoalescingRepository repository;

  public QueuedBatchReader(CoalescingRepository repository) {
    this.repository = repository;
  }

  /** Up to {@code limit} siblings of {@code leader}. */
  public Candidates candidates(TransactionEntity leader, int limit) {
    CoalescingRepository.Scope last = CoalescingRepository.Scope.PAIR;
    for (CoalescingRepository.Scope scope : CoalescingRepository.Scope.values()) {
      last = scope;
      List<TransactionEntity> siblings =
          repository.siblings(
              scope,
              Objects.requireNonNull(leader.getSource()),
              Objects.requireNonNull(leader.getDestination()),
              leader.getCurrency(),
              leader.getTransactionId(),
              Objects.requireNonNull(leader.getId()),
              leader.getCreatedAt(),
              limit);
      if (!siblings.isEmpty()) {
        return new Candidates(scope.tag(), siblings);
      }
    }
    return new Candidates(last.tag(), List.of());
  }
}
