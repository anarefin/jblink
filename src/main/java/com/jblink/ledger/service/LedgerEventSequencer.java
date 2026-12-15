package com.jblink.ledger.service;

/**
 * Gives committed events their seqs (ADR 0006). A change writes its events to {@code
 * ledger_event_inbox} without a seq; the sequencer moves them to {@code ledger_events} in commit
 * order with gap-free seqs. It runs as a leader-elected worker job and before every read of the
 * event feed.
 */
public interface LedgerEventSequencer {

  /**
   * Sequences committed events, batch by batch, until the inbox is empty or {@code
   * ledger.events.sequencer.max-batches} batches ran. Each batch is its own transaction.
   *
   * @return the events given a seq
   */
  long drain();
}
