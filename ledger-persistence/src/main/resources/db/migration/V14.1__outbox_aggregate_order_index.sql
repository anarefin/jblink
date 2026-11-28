-- Ticket 14 (04 §8, D-4). Runs as ledger_owner.
-- The relay and the after-commit fast path hold an event back while an earlier event of the same
-- aggregate is undelivered, so ENQUEUE events of one source balance reach its partition stream in
-- acceptance order. This index serves that lookup.
CREATE INDEX outbox_events_aggregate_order_idx
  ON ledger.outbox_events (tenant_id, aggregate_type, aggregate_id, id)
  WHERE status IN ('pending', 'processing');
