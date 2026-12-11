-- Jledger ticket 02 (Q14/15; D-102.1, D-102.2): fund lineage and the backup API are removed. Forward-only:
-- V37.1 and V39.1 stay applied and unedited; this migration undoes what they left behind. Runs as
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

-- Backup (V39.1): pg_dump no longer runs as ledger_admin. V39.1 granted read access on everything
-- that existed then; the V1 default privileges already cover every table ledger_owner created, so
-- the only access V39.1 added is to Flyway's own history table, which predates V1.
REVOKE SELECT ON ledger.flyway_schema_history FROM ledger_admin;
