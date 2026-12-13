-- ADR 0006: events get their seq after commit. Until now every posting locked the single row of
-- ledger_event_counters to take a gap-free seq and held it through the WAL flush, so every commit
-- in the ledger ran one after another (75-86 % of backends waited on it under load).
--
-- A change now writes its events here, in its own transaction, with no seq and no shared lock.
-- The event sequencer (LedgerEventSequencer: a leader-elected worker job, and a catch-up pass on
-- every GET /events) moves committed rows to ledger_events in batches. It is the only user of
-- ledger_event_counters now, so seqs stay gap-free.
--
-- Order: rows are taken in commit order (pg_xact_commit_timestamp, needs
-- track_commit_timestamp=on; then xid, then id for the events of one transaction). A transaction
-- that another one waited for has finished before that one can commit, so it is always visible
-- in the same batch or an earlier one: a change is never given a seq below one it depends on.
-- Runs as ledger_owner.
CREATE TABLE ledger.ledger_event_inbox (
  id             BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  event_id       UUID NOT NULL,
  dedup_key      TEXT NOT NULL,
  type           TEXT NOT NULL,
  aggregate_type TEXT NOT NULL,
  aggregate_id   TEXT NOT NULL,
  payload        JSONB NOT NULL,
  occurred_at    TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
  -- The writing transaction, for its commit timestamp.
  xid            XID8 NOT NULL DEFAULT pg_current_xact_id(),
  -- A replayed write of the same event waits here, so it is recorded once; the sequencer also
  -- drops a row whose key is already in ledger_event_keys.
  CONSTRAINT ledger_event_inbox_dedup_key UNIQUE (dedup_key)
);
-- The sequencer is the only reader and it empties the table, so it stays small; vacuum it often.
ALTER TABLE ledger.ledger_event_inbox SET (
  autovacuum_vacuum_scale_factor = 0,
  autovacuum_vacuum_threshold = 10000
);
GRANT SELECT, INSERT, DELETE ON ledger.ledger_event_inbox TO ledger_app;
GRANT USAGE ON SEQUENCE ledger.ledger_event_inbox_id_seq TO ledger_app;

COMMENT ON TABLE ledger.ledger_event_inbox IS
  'Committed events waiting for their seq (ADR 0006); emptied by the event sequencer.';
COMMENT ON TABLE ledger.ledger_event_counters IS
  'The last seq given out. Only the event sequencer locks it (ADR 0006), never a posting.';
