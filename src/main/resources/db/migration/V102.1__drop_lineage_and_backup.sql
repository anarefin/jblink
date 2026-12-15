-- Jledger ticket 02 (Q14/15; D-102.1, D-102.2): fund lineage and the backup API are removed. Forward-only:
-- V37.1 stays applied and unedited; this migration undoes what it left behind. Runs as
-- ledger_owner.
--
-- The shadow (@{provider}_{identity}_lineage) and aggregate (@{identity}_lineage) balances and the
-- transactions that moved money through them are ordinary ledger rows, so they are kept.

-- Lineage (V37.1): the provider mappings, the pending-event index and any undelivered events.
DROP TABLE IF EXISTS ledger.lineage_mappings;
DROP INDEX IF EXISTS ledger.outbox_events_lineage_pending_idx;
DELETE FROM ledger.outbox_events WHERE event_type = 'LINEAGE';

-- The balance's lineage settings (V7.1); dropping allocation_strategy drops its CHECK too.
ALTER TABLE ledger.balances
  DROP COLUMN IF EXISTS track_fund_lineage,
  DROP COLUMN IF EXISTS allocation_strategy;
