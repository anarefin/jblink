-- Jledger ticket 17 (Q4, Q8, Q11; spec Phase 5 items 1, 2 and 6; D-117.1, D-117.2). Runs as
-- ledger_owner.
--
-- 1. EOD snapshots: each tenant's end-of-day run stamps its snapshots with the tenant-local
--    business date it closes. At most one EOD snapshot per balance per business date; ad hoc
--    snapshots (POST /balances-snapshots) keep their one-per-UTC-day rule. Snapshots become fully
--    append-only: no UPDATE (meta_data included), DELETE or TRUNCATE, for any role.
-- 2. ledger.eod_runs: one row per tenant and business date with the integrity check's outcome
--    (sum of balances per currency is zero, hash chain verified). Append-only.
-- 3. ledger.exports: CSV export jobs (transactions, balance snapshots) streamed to MinIO/S3.

ALTER TABLE ledger.balance_snapshots ADD COLUMN business_date DATE;

DROP INDEX ledger.uq_snapshot_balance_day;
CREATE UNIQUE INDEX uq_snapshot_balance_day
  ON ledger.balance_snapshots (balance_id, ((snapshot_time AT TIME ZONE 'UTC')::date))
  WHERE business_date IS NULL;
CREATE UNIQUE INDEX uq_snapshot_balance_business_date
  ON ledger.balance_snapshots (balance_id, business_date)
  WHERE business_date IS NOT NULL;
CREATE INDEX balance_snapshots_tenant_business_date_idx
  ON ledger.balance_snapshots (tenant_id, business_date)
  WHERE business_date IS NOT NULL;
CREATE INDEX balance_snapshots_tenant_time_idx
  ON ledger.balance_snapshots (tenant_id, snapshot_time);

DROP TRIGGER balance_snapshots_guard_immutable ON ledger.balance_snapshots;
DROP FUNCTION ledger.balance_snapshots_guard_immutable();
CREATE TRIGGER balance_snapshots_append_only
  BEFORE UPDATE OR DELETE ON ledger.balance_snapshots
  FOR EACH ROW EXECUTE FUNCTION ledger.guard_append_only();
CREATE TRIGGER balance_snapshots_no_truncate
  BEFORE TRUNCATE ON ledger.balance_snapshots
  FOR EACH STATEMENT EXECUTE FUNCTION ledger.guard_append_only();
REVOKE UPDATE, DELETE, TRUNCATE ON ledger.balance_snapshots FROM ledger_app, ledger_admin;

-- The exports read transactions of a tenant by creation time.
CREATE INDEX IF NOT EXISTS transactions_tenant_created_idx
  ON ledger.transactions (tenant_id, created_at, id);

CREATE TABLE ledger.eod_runs (
  id             BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  tenant_id      TEXT NOT NULL REFERENCES ledger.tenants,
  business_date  DATE NOT NULL,
  timezone       TEXT NOT NULL,
  snapshot_time  TIMESTAMPTZ NOT NULL,
  snapshots      INT NOT NULL,
  passed         BOOLEAN NOT NULL,
  details        JSONB NOT NULL,
  created_at     TIMESTAMPTZ NOT NULL DEFAULT now(),
  CONSTRAINT eod_runs_tenant_business_date UNIQUE (tenant_id, business_date)
);
CREATE TRIGGER eod_runs_append_only
  BEFORE UPDATE OR DELETE ON ledger.eod_runs
  FOR EACH ROW EXECUTE FUNCTION ledger.guard_append_only();
CREATE TRIGGER eod_runs_no_truncate
  BEFORE TRUNCATE ON ledger.eod_runs
  FOR EACH STATEMENT EXECUTE FUNCTION ledger.guard_append_only();
SELECT ledger.apply_tenant_rls('ledger.eod_runs');
GRANT SELECT, INSERT ON ledger.eod_runs TO ledger_app;
GRANT USAGE, SELECT ON SEQUENCE ledger.eod_runs_id_seq TO ledger_app;
GRANT SELECT ON ledger.eod_runs TO ledger_admin;

CREATE TABLE ledger.exports (
  export_id     TEXT PRIMARY KEY,
  tenant_id     TEXT NOT NULL REFERENCES ledger.tenants,
  from_date     DATE NOT NULL,
  to_date       DATE NOT NULL,
  kinds         TEXT[] NOT NULL,
  trigger       TEXT NOT NULL,
  status        TEXT NOT NULL,
  object_keys   JSONB NOT NULL DEFAULT '{}',
  row_counts    JSONB NOT NULL DEFAULT '{}',
  error         TEXT,
  created_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
  started_at    TIMESTAMPTZ,
  completed_at  TIMESTAMPTZ,
  CONSTRAINT exports_range CHECK (from_date <= to_date),
  CONSTRAINT exports_kinds CHECK (
    cardinality(kinds) > 0 AND kinds <@ ARRAY['transactions', 'balance_snapshots']),
  CONSTRAINT exports_trigger CHECK (trigger IN ('API', 'EOD')),
  CONSTRAINT exports_status CHECK (status IN ('pending', 'running', 'done', 'failed'))
);
CREATE INDEX exports_tenant_created_idx ON ledger.exports (tenant_id, created_at DESC);
SELECT ledger.apply_tenant_rls('ledger.exports');
GRANT SELECT, INSERT, UPDATE ON ledger.exports TO ledger_app;
GRANT SELECT ON ledger.exports TO ledger_admin;
