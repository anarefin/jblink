-- Ticket 07 (02 §2.4; 01 §3.2 BAL-1..3; AM-1; D-10; D-15 / ADR 0003). Runs as ledger_owner.
-- identity_id has no foreign key yet: ticket 29 adds it with the identity table (ruling 3).
CREATE TABLE ledger.balances (
  id                      BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  tenant_id               TEXT NOT NULL REFERENCES ledger.tenants,
  balance_id              TEXT NOT NULL UNIQUE,
  ledger_id               TEXT NOT NULL REFERENCES ledger.ledgers (ledger_id),
  identity_id             TEXT,
  indicator               TEXT,
  currency                TEXT NOT NULL,
  precision               BIGINT,
  balance                 NUMERIC(78,0) NOT NULL DEFAULT 0,
  credit_balance          NUMERIC(78,0) NOT NULL DEFAULT 0,
  debit_balance           NUMERIC(78,0) NOT NULL DEFAULT 0,
  inflight_balance        NUMERIC(78,0) NOT NULL DEFAULT 0,
  inflight_credit_balance NUMERIC(78,0) NOT NULL DEFAULT 0,
  inflight_debit_balance  NUMERIC(78,0) NOT NULL DEFAULT 0,
  version                 BIGINT NOT NULL DEFAULT 1,
  track_fund_lineage      BOOLEAN NOT NULL DEFAULT FALSE,
  allocation_strategy     TEXT NOT NULL DEFAULT 'FIFO',
  inflight_expires_at     TIMESTAMPTZ,
  created_at              TIMESTAMPTZ NOT NULL DEFAULT now(),
  meta_data               JSONB NOT NULL DEFAULT '{}',
  -- D-15: NULL until fixed by POST /balances or the balance's first transaction.
  CONSTRAINT bal_precision_positive CHECK (precision >= 1),
  -- BAL-3: only balance and inflight_balance may go negative.
  CONSTRAINT bal_credit_nonneg CHECK (credit_balance >= 0),
  CONSTRAINT bal_debit_nonneg CHECK (debit_balance >= 0),
  CONSTRAINT bal_inflight_credit_nonneg CHECK (inflight_credit_balance >= 0),
  CONSTRAINT bal_inflight_debit_nonneg CHECK (inflight_debit_balance >= 0),
  -- BAL-1, BAL-2.
  CONSTRAINT bal_eq CHECK (balance = credit_balance - debit_balance),
  CONSTRAINT bal_if_eq CHECK (inflight_balance = inflight_credit_balance - inflight_debit_balance),
  CONSTRAINT bal_allocation_strategy
    CHECK (allocation_strategy IN ('FIFO', 'LIFO', 'PROPORTIONAL')),
  -- D-10: tenant-scoped. NULL indicators never collide.
  CONSTRAINT uq_indicator_currency UNIQUE (tenant_id, indicator, currency)
);
CREATE INDEX balances_tenant_created_at_idx ON ledger.balances (tenant_id, created_at DESC);
CREATE INDEX balances_identity_id_idx ON ledger.balances (identity_id);
CREATE INDEX balances_ledger_id_idx ON ledger.balances (ledger_id);
CREATE INDEX balances_tenant_currency_identity_idx
  ON ledger.balances (tenant_id, currency, identity_id);
CREATE INDEX balances_meta_data_idx ON ledger.balances USING GIN (meta_data);

-- 01 §3.2 and D-15: currency never changes, and a fixed precision is never changed or unset.
CREATE FUNCTION ledger.balances_guard_immutable() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  IF NEW.currency IS DISTINCT FROM OLD.currency THEN
    RAISE EXCEPTION 'balance currency cannot change (balance %)', OLD.balance_id
      USING ERRCODE = 'check_violation';
  END IF;
  IF OLD.precision IS NOT NULL AND NEW.precision IS DISTINCT FROM OLD.precision THEN
    RAISE EXCEPTION 'balance precision is fixed and cannot change (balance %)', OLD.balance_id
      USING ERRCODE = 'check_violation';
  END IF;
  RETURN NEW;
END
$$;
CREATE TRIGGER balances_guard_immutable
  BEFORE UPDATE ON ledger.balances
  FOR EACH ROW EXECUTE FUNCTION ledger.balances_guard_immutable();

SELECT ledger.apply_tenant_rls('ledger.balances');
GRANT SELECT, INSERT, UPDATE ON ledger.balances TO ledger_app;
GRANT USAGE, SELECT ON SEQUENCE ledger.balances_id_seq TO ledger_app;
