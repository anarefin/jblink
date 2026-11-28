-- Ticket 36 (08 §5.3-5.4): what a reconciliation run needs to resume after a restart. Runs as
-- ledger_owner. V35.1 created every reconciliation table; this only adds columns and indexes.
--
--   * strategy, grouping_criteria and the matching rules (a snapshot of their criteria, taken at
--     start) are stored with the run, so a run resumed by another worker matches exactly as the
--     first one did, even if a rule is edited or deleted meanwhile.
--   * reconciliation_progress.last_processed_external_txn_id holds the last processed external
--     transaction id (one_to_one, one_to_many) or the last processed external group key
--     (many_to_one); it advances in the same database transaction as the matches it covers.

ALTER TABLE ledger.reconciliations
  ADD COLUMN strategy          TEXT,
  ADD COLUMN grouping_criteria TEXT,
  ADD COLUMN matching_rules    JSONB,
  ADD CONSTRAINT reconciliations_strategy
    CHECK (strategy IS NULL OR strategy IN ('one_to_one', 'one_to_many', 'many_to_one'));

-- The worker's poll for runs to start or resume, across tenants (ledger_admin).
CREATE INDEX reconciliations_open_idx ON ledger.reconciliations (id)
  WHERE status IN ('started', 'in_progress');

-- An internal transaction is matched at most once per run; the candidate queries anti-join on it.
CREATE UNIQUE INDEX matches_run_pair_idx
  ON ledger.matches (tenant_id, reconciliation_id, internal_transaction_id, external_transaction_id);
CREATE UNIQUE INDEX unmatched_run_external_idx
  ON ledger.unmatched (tenant_id, reconciliation_id, external_transaction_id);
