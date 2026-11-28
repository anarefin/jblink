package com.jblink.ledger.service.impl;

import com.jblink.ledger.persistence.repository.CoalescingRepository;
import com.jblink.ledger.persistence.repository.TransactionRepository;
import com.jblink.ledger.service.QueuedPairService;
import java.util.Optional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** {@link QueuedPairService} under RLS, in a read-only transaction of the bound tenant. */
@Service
@Transactional(readOnly = true)
public class QueuedPairServiceImpl implements QueuedPairService {

  private final TransactionRepository transactions;
  private final CoalescingRepository coalescing;

  public QueuedPairServiceImpl(
      TransactionRepository transactions, CoalescingRepository coalescing) {
    this.transactions = transactions;
    this.coalescing = coalescing;
  }

  @Override
  public Optional<Pair> pairOf(String transactionId) {
    return transactions
        .findByTransactionId(transactionId)
        .flatMap(t -> {
          String source = t.getSource();
          String destination = t.getDestination();
          return source == null || destination == null
              ? Optional.empty()
              : Optional.of(new Pair(source, destination, t.getCurrency()));
        });
  }

  @Override
  public long pendingOnPair(Pair pair, String excludedTransactionId) {
    return coalescing.pendingOnPair(
        pair.source(), pair.destination(), pair.currency(), excludedTransactionId);
  }
}
