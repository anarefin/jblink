package com.jblink.ledger.service.impl;

import com.jblink.ledger.service.LedgerEventSequencer;
import com.jblink.ledger.service.LedgerEventService;
import com.jblink.ledger.service.config.EventSequencerProperties;
import com.jblink.ledger.service.model.EventPage;
import com.jblink.ledger.service.model.LedgerEvent;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;

/**
 * The event feed (jledger 10). Events get their seqs after commit (ADR 0006), so a read first runs
 * the {@link LedgerEventSequencer} ({@code ledger.events.sequencer.catch-up-on-read}): every event
 * committed before the request is in the page. The page itself is one read-only transaction ({@link
 * LedgerEventFeedReader}), started after the sequencer's own transactions have ended.
 */
@Service
public class LedgerEventServiceImpl implements LedgerEventService {

  private final LedgerEventFeedReader reader;
  private final LedgerEventSequencer sequencer;
  private final boolean catchUpOnRead;

  LedgerEventServiceImpl(
      LedgerEventFeedReader reader,
      LedgerEventSequencer sequencer,
      EventSequencerProperties properties) {
    this.reader = reader;
    this.sequencer = sequencer;
    this.catchUpOnRead = properties.catchUpOnRead();
  }

  @Override
  public EventPage feed(long after, int limit, @Nullable String type) {
    if (catchUpOnRead) {
      sequencer.drain();
    }
    List<LedgerEvent> page = reader.page(after, limit, type);
    return new EventPage(page, page.isEmpty() ? after : page.getLast().seq());
  }
}
