-- jledger ticket 09 (Q1, Q11, Phase 5 item 1): each tenant's IANA timezone, used by the daily jobs
-- (self-reconciliation, EOD snapshots) to find the tenant's day boundary. Runs as ledger_owner.
-- Existing tenants get the default, Asia/Dhaka. The application checks the value is an IANA zone
-- ID (400 TENANT_INVALID_TIMEZONE); Postgres only refuses an empty one.

ALTER TABLE ledger.tenants
  ADD COLUMN timezone TEXT NOT NULL DEFAULT 'Asia/Dhaka'
    CONSTRAINT tenants_timezone_not_blank CHECK (btrim(timezone) <> '');
