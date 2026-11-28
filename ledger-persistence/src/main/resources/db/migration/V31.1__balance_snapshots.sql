-- Ticket 31 (02 §2.9, 03 §12; Jblink sql/1740373196.sql, 1793212597.sql). Runs as ledger_owner.
-- One snapshot per balance per UTC day; last_tx_seq is ledger.transactions.id (the apply sequence)
-- of the latest APPLIED row touching the balance when the snapshot was taken.
CREATE TABLE ledger.balance_snapshots (
  id                      BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  tenant_id               TEXT NOT NULL REFERENCES ledger.tenants,
  balance_id              TEXT NOT NULL REFERENCES ledger.balances (balance_id),
  ledger_id               TEXT NOT NULL REFERENCES ledger.ledgers (ledger_id),
  balance                 NUMERIC(78,0) NOT NULL,
  credit_balance          NUMERIC(78,0) NOT NULL,
  debit_balance           NUMERIC(78,0) NOT NULL,
  inflight_balance        NUMERIC(78,0) NOT NULL,
  inflight_credit_balance NUMERIC(78,0) NOT NULL,
  inflight_debit_balance  NUMERIC(78,0) NOT NULL,
  currency                TEXT NOT NULL,
  snapshot_time           TIMESTAMPTZ NOT NULL,
  last_tx_id              TEXT,
  last_tx_seq             BIGINT,
  created_at              TIMESTAMPTZ NOT NULL DEFAULT now(),
  meta_data               JSONB NOT NULL DEFAULT '{}'
);
-- At most one per balance per UTC day; the writer inserts with ON CONFLICT DO NOTHING.
CREATE UNIQUE INDEX uq_snapshot_balance_day
  ON ledger.balance_snapshots (balance_id, ((snapshot_time AT TIME ZONE 'UTC')::date));
CREATE INDEX balance_snapshots_balance_time_idx
  ON ledger.balance_snapshots (balance_id, snapshot_time DESC);
CREATE INDEX balance_snapshots_ledger_time_idx
  ON ledger.balance_snapshots (ledger_id, snapshot_time);

-- 02 §2.9: every column except meta_data is immutable (as transactions_guard_immutable, V8.1).
CREATE FUNCTION ledger.balance_snapshots_guard_immutable() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  IF (to_jsonb(NEW) - 'meta_data') IS DISTINCT FROM (to_jsonb(OLD) - 'meta_data') THEN
    RAISE EXCEPTION 'balance snapshot % is immutable: only meta_data can change', OLD.id
      USING ERRCODE = 'check_violation';
  END IF;
  RETURN NEW;
END
$$;
CREATE TRIGGER balance_snapshots_guard_immutable
  BEFORE UPDATE ON ledger.balance_snapshots
  FOR EACH ROW EXECUTE FUNCTION ledger.balance_snapshots_guard_immutable();

SELECT ledger.apply_tenant_rls('ledger.balance_snapshots');
GRANT SELECT, INSERT, UPDATE ON ledger.balance_snapshots TO ledger_app;
GRANT USAGE, SELECT ON SEQUENCE ledger.balance_snapshots_id_seq TO ledger_app;
