-- Ticket 30 (02 §2.5, §3; D-10; 08 §8): accounts under the RLS template. Runs as ledger_owner.
-- ledger_id is the stored ledger id (general_ledger_id:<tenant> for the general ledger, 02 §2.2).
-- Foreign-key checks bypass RLS, so the service checks the ledger, identity and balance under RLS
-- before it inserts. Numbers are unique per tenant only (D-10); public ids are globally unique.
CREATE TABLE ledger.accounts (
  id          BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  tenant_id   TEXT NOT NULL REFERENCES ledger.tenants,
  account_id  TEXT NOT NULL UNIQUE,
  name        TEXT NOT NULL,
  number      TEXT NOT NULL,
  bank_name   TEXT NOT NULL,
  currency    TEXT NOT NULL,
  ledger_id   TEXT NOT NULL CONSTRAINT accounts_ledger_id_fkey
                REFERENCES ledger.ledgers (ledger_id),
  identity_id TEXT NOT NULL CONSTRAINT accounts_identity_id_fkey
                REFERENCES ledger.identity (identity_id),
  balance_id  TEXT NOT NULL CONSTRAINT accounts_balance_id_fkey
                REFERENCES ledger.balances (balance_id),
  created_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
  meta_data   JSONB NOT NULL DEFAULT '{}',
  CONSTRAINT uq_account_number UNIQUE (tenant_id, number)
);
CREATE INDEX accounts_tenant_created_at_idx ON ledger.accounts (tenant_id, created_at DESC);
CREATE INDEX accounts_identity_id_idx ON ledger.accounts (identity_id);
CREATE INDEX accounts_balance_id_idx ON ledger.accounts (balance_id);

SELECT ledger.apply_tenant_rls('ledger.accounts');
-- No update endpoint and no delete (08 §8).
GRANT SELECT, INSERT ON ledger.accounts TO ledger_app;
GRANT USAGE, SELECT ON SEQUENCE ledger.accounts_id_seq TO ledger_app;
