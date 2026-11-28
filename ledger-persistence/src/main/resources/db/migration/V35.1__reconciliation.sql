-- Ticket 35 (02 §2.13, 08 §5, 07 §2): every reconciliation table, under the RLS template. Ticket 35
-- writes external_transactions (uploads) and matching_rules; ticket 36 (runs) writes the rest.
-- Runs as ledger_owner.
--
-- Differences from 02 §2.13, all for tenant scoping:
--   * external_transactions.id is the statement's own id (or a generated ext_<uuidv7>), so it is
--     unique only within one upload of one tenant: PRIMARY KEY (tenant_id, upload_id, id).
--   * matches and unmatched name an external transaction by external_transaction_id; its upload is
--     the reconciliation's upload_id. reconciliation_id and rule_id stay globally unique
--     (server-generated UUIDv7), as in 02.
--   * amounts are unbounded NUMERIC (major units, exactly as written in the statement).

CREATE TABLE ledger.external_transactions (
  tenant_id   TEXT NOT NULL REFERENCES ledger.tenants,
  upload_id   TEXT NOT NULL,
  id          TEXT NOT NULL,
  amount      NUMERIC NOT NULL,
  reference   VARCHAR(255),
  currency    TEXT,
  description TEXT,
  date        TIMESTAMPTZ,
  source      VARCHAR(255),
  created_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
  CONSTRAINT external_transactions_pkey PRIMARY KEY (tenant_id, upload_id, id)
);
SELECT ledger.apply_tenant_rls('ledger.external_transactions');
GRANT SELECT, INSERT, UPDATE, DELETE ON ledger.external_transactions TO ledger_app;

CREATE TABLE ledger.matching_rules (
  id          BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  tenant_id   TEXT NOT NULL REFERENCES ledger.tenants,
  rule_id     TEXT NOT NULL UNIQUE,
  name        VARCHAR(255) NOT NULL,
  description TEXT,
  criteria    JSONB NOT NULL,
  created_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX matching_rules_tenant_created_at_idx ON ledger.matching_rules (tenant_id, created_at);
SELECT ledger.apply_tenant_rls('ledger.matching_rules');
GRANT SELECT, INSERT, UPDATE, DELETE ON ledger.matching_rules TO ledger_app;
GRANT USAGE, SELECT ON SEQUENCE ledger.matching_rules_id_seq TO ledger_app;

CREATE TABLE ledger.reconciliations (
  id                     BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  tenant_id              TEXT NOT NULL REFERENCES ledger.tenants,
  reconciliation_id      TEXT NOT NULL UNIQUE,
  upload_id              TEXT NOT NULL,
  status                 TEXT NOT NULL
    CHECK (status IN ('started', 'in_progress', 'completed', 'failed')),
  matched_transactions   INT NOT NULL DEFAULT 0,
  unmatched_transactions INT NOT NULL DEFAULT 0,
  is_dry_run             BOOLEAN NOT NULL DEFAULT FALSE,
  started_at             TIMESTAMPTZ,
  completed_at           TIMESTAMPTZ
);
CREATE INDEX reconciliations_tenant_upload_idx ON ledger.reconciliations (tenant_id, upload_id);
SELECT ledger.apply_tenant_rls('ledger.reconciliations');
GRANT SELECT, INSERT, UPDATE, DELETE ON ledger.reconciliations TO ledger_app;
GRANT USAGE, SELECT ON SEQUENCE ledger.reconciliations_id_seq TO ledger_app;

CREATE TABLE ledger.matches (
  id                      BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  tenant_id               TEXT NOT NULL REFERENCES ledger.tenants,
  external_transaction_id TEXT NOT NULL,
  internal_transaction_id TEXT NOT NULL,
  reconciliation_id       TEXT NOT NULL,
  amount                  NUMERIC NOT NULL,
  date                    TIMESTAMPTZ
);
CREATE INDEX matches_tenant_reconciliation_idx ON ledger.matches (tenant_id, reconciliation_id);
SELECT ledger.apply_tenant_rls('ledger.matches');
GRANT SELECT, INSERT, UPDATE, DELETE ON ledger.matches TO ledger_app;
GRANT USAGE, SELECT ON SEQUENCE ledger.matches_id_seq TO ledger_app;

CREATE TABLE ledger.unmatched (
  id                      BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  tenant_id               TEXT NOT NULL REFERENCES ledger.tenants,
  external_transaction_id TEXT NOT NULL,
  reconciliation_id       TEXT NOT NULL,
  date                    TIMESTAMPTZ
);
CREATE INDEX unmatched_tenant_reconciliation_idx ON ledger.unmatched (tenant_id, reconciliation_id);
SELECT ledger.apply_tenant_rls('ledger.unmatched');
GRANT SELECT, INSERT, UPDATE, DELETE ON ledger.unmatched TO ledger_app;
GRANT USAGE, SELECT ON SEQUENCE ledger.unmatched_id_seq TO ledger_app;

CREATE TABLE ledger.reconciliation_progress (
  tenant_id                      TEXT NOT NULL REFERENCES ledger.tenants,
  reconciliation_id              TEXT PRIMARY KEY,
  processed_count                BIGINT NOT NULL DEFAULT 0,
  last_processed_external_txn_id TEXT
);
SELECT ledger.apply_tenant_rls('ledger.reconciliation_progress');
GRANT SELECT, INSERT, UPDATE, DELETE ON ledger.reconciliation_progress TO ledger_app;
