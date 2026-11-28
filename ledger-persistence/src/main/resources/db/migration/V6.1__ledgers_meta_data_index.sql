-- Ticket 06 (05 §13.2): meta_data.<key> equality filters compile to JSONB containment (@>),
-- which this index serves. No new table, so no new RLS policy.
CREATE INDEX ledgers_meta_data_gin_idx ON ledger.ledgers USING GIN (meta_data jsonb_path_ops);
