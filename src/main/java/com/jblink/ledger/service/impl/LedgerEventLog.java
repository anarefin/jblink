package com.jblink.ledger.service.impl;

import com.jblink.ledger.common.util.IdGenerator;
import com.jblink.ledger.persistence.repository.LedgerEventRepository;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.core.Ordered;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * The {@link LedgerEventSink}: every event goes to the event log (jledger 10, Q13, D-110.1) in the
 * database transaction of the change it reports.
 *
 * <p>Events emitted in a transaction are kept in emission order and written just before it commits
 * ({@link TransactionSynchronization#beforeCommit}) to {@code ledger_event_inbox}, without a seq
 * and without any shared lock (ADR 0006). The {@link LedgerEventSequencer} gives them their
 * gap-free seqs after the commit, in commit order, and moves them to {@code ledger_events}. An
 * event whose dedup key was recorded before is skipped, so a replayed write is recorded once. A
 * rollback discards the buffer and the inbox rows together. An event emitted after the buffer was
 * written is never dropped: from a later {@code beforeCommit} it is written at once, in the same
 * transaction; after that ({@code afterCommit}, {@code afterCompletion}) the emit fails with an
 * {@link IllegalStateException}. Event ids come from the {@link IdGenerator}.
 */
@Component
@Transactional(propagation = Propagation.MANDATORY)
class LedgerEventLog implements LedgerEventSink {

  private final LedgerEventRepository events;
  private final IdGenerator ids;

  LedgerEventLog(LedgerEventRepository events, IdGenerator ids) {
    this.events = events;
    this.ids = ids;
  }

  @Override
  public void emit(
      String event,
      String aggregateType,
      String aggregateId,
      String dedupKey,
      Map<String, Object> payload) {
    Pending p =
        new Pending(event, aggregateType, aggregateId, dedupKey, new LinkedHashMap<>(payload));
    if (TransactionSynchronizationManager.isSynchronizationActive()) {
      Buffer b = buffer();
      if (!b.drained) {
        b.pending.add(p);
      } else if (b.committing) {
        write(List.of(p)); // a later beforeCommit: still in the transaction, write it now
      } else {
        throw new IllegalStateException(
            "ledger event "
                + event
                + " emitted after its transaction's events were written; emit it before the"
                + " commit");
      }
    } else {
      write(List.of(p)); // no synchronization to defer to: write in the caller's transaction now
    }
  }

  /** This transaction's buffer, registered on first use. */
  private Buffer buffer() {
    for (TransactionSynchronization s : TransactionSynchronizationManager.getSynchronizations()) {
      if (s instanceof Buffer b && b.owner.equals(this)) {
        return b;
      }
    }
    Buffer b = new Buffer(this);
    TransactionSynchronizationManager.registerSynchronization(b);
    return b;
  }

  /** Writes {@code pending} to the inbox, in emission order; the sequencer gives the seqs. */
  void write(List<Pending> pending) {
    for (Pending p : pending) {
      events.insertPending(
          ids.nextUuid(), p.dedupKey(), p.event(), p.aggregateType(), p.aggregateId(), p.payload());
    }
  }

  record Pending(
      String event,
      String aggregateType,
      String aggregateId,
      String dedupKey,
      Map<String, Object> payload) {}

  private static final class Buffer implements TransactionSynchronization {
    private final LedgerEventLog owner;
    private final List<Pending> pending = new ArrayList<>();
    private boolean drained;
    private boolean committing;

    Buffer(LedgerEventLog owner) {
      this.owner = owner;
    }

    @Override
    public int getOrder() {
      return Ordered.LOWEST_PRECEDENCE;
    }

    @Override
    public void beforeCommit(boolean readOnly) {
      List<Pending> batch = List.copyOf(pending);
      pending.clear();
      drained = true;
      committing = true;
      owner.write(batch);
    }

    @Override
    public void beforeCompletion() {
      committing = false;
      drained = true;
    }
  }
}
