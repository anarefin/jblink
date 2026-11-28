-- Ticket 28 (02 §2.6, 01 §3.5, 08 §3). Runs as ledger_owner.
-- value is the threshold as sent (NUMERIC, not Jblink's DOUBLE PRECISION); precise_value is
-- round_half_up(value x precision) in minor units, which is what conditions compare against.
-- condition_state / state_version are the edge trigger's compare-and-swap state: state_version is
-- the balance version of the last evaluation that won the CAS, so an older evaluation never wins.
CREATE TABLE ledger.balance_monitors (
  id               BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  tenant_id        TEXT NOT NULL REFERENCES ledger.tenants,
  monitor_id       TEXT NOT NULL UNIQUE,
  balance_id       TEXT NOT NULL REFERENCES ledger.balances (balance_id),
  field            TEXT NOT NULL CHECK (field IN ('debit_balance', 'credit_balance', 'balance',
                     'inflight_debit_balance', 'inflight_credit_balance', 'inflight_balance')),
  operator         TEXT NOT NULL CHECK (operator IN ('>', '<', '>=', '<=', '=', '!=')),
  value            NUMERIC NOT NULL,
  precision        BIGINT NOT NULL DEFAULT 1 CHECK (precision >= 1),
  precise_value    NUMERIC(78,0) NOT NULL,
  description      TEXT,
  call_back_url    TEXT,
  trigger_type     TEXT NOT NULL DEFAULT 'edge' CHECK (trigger_type IN ('edge', 'level')),
  condition_state  BOOLEAN NOT NULL DEFAULT FALSE,
  state_version    BIGINT NOT NULL DEFAULT 0,
  state_changed_at TIMESTAMPTZ,
  created_at       TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX balance_monitors_balance_id_idx ON ledger.balance_monitors (balance_id);
CREATE INDEX balance_monitors_tenant_id_idx ON ledger.balance_monitors (tenant_id, id);

SELECT ledger.apply_tenant_rls('ledger.balance_monitors');
GRANT SELECT, INSERT, UPDATE, DELETE ON ledger.balance_monitors TO ledger_app;
GRANT USAGE, SELECT ON SEQUENCE ledger.balance_monitors_id_seq TO ledger_app;
