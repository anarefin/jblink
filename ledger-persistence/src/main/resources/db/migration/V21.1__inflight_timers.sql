-- Ticket 21 (03 §7 IF-11, 04 §5). Runs as ledger_owner.
-- Inflight auto-void and auto-commit timers: an INFLIGHT row with inflight_expiry_date or
-- inflight_commit_date writes an INFLIGHT_TIMER outbox event in its own transaction; the relay puts
-- it on the inflight delay ZSET. The date columns stay the durable record of every timer.
--
-- Parallel tickets that add an outbox type must re-create this constraint with every value.
ALTER TABLE ledger.outbox_events DROP CONSTRAINT outbox_event_type;
ALTER TABLE ledger.outbox_events ADD CONSTRAINT outbox_event_type CHECK
  (event_type IN ('ENQUEUE', 'WEBHOOK', 'INDEX', 'HOOK', 'LINEAGE', 'MONITOR_EVAL',
                  'INFLIGHT_TIMER'));

-- The sweeper's lookup of overdue timers (InflightRepository.OVERDUE_TIMERS; ticket 17).
CREATE INDEX transactions_inflight_expiry_idx
  ON ledger.transactions (inflight_expiry_date)
  WHERE status = 'INFLIGHT' AND inflight_expiry_date IS NOT NULL;
CREATE INDEX transactions_inflight_commit_idx
  ON ledger.transactions (inflight_commit_date)
  WHERE status = 'INFLIGHT' AND inflight_commit_date IS NOT NULL;
