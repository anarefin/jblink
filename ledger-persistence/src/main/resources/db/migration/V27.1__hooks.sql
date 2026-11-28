-- Ticket 27 (02 §2.12, D-5): pre- and post-transaction hooks, stored per tenant under the RLS
-- template (they were Redis-only in Jblink). Runs as ledger_owner.

CREATE TABLE ledger.hooks (
  id              BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  tenant_id       TEXT NOT NULL REFERENCES ledger.tenants,
  hook_id         TEXT NOT NULL UNIQUE,
  name            TEXT NOT NULL,
  url             TEXT NOT NULL,
  type            TEXT NOT NULL CHECK (type IN ('PRE_TRANSACTION', 'POST_TRANSACTION')),
  active          BOOLEAN NOT NULL DEFAULT TRUE,
  timeout_seconds INT NOT NULL DEFAULT 30 CHECK (timeout_seconds BETWEEN 1 AND 60),
  retry_count     INT NOT NULL DEFAULT 3 CHECK (retry_count BETWEEN 0 AND 10),
  created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
  last_run        TIMESTAMPTZ,
  last_success    TIMESTAMPTZ
);
-- The active hooks of one (tenant, type), read on a cache miss at every transaction.
CREATE INDEX hooks_active_idx ON ledger.hooks (tenant_id, type, id) WHERE active;
SELECT ledger.apply_tenant_rls('ledger.hooks');
GRANT SELECT, INSERT, UPDATE, DELETE ON ledger.hooks TO ledger_app;
GRANT USAGE, SELECT ON SEQUENCE ledger.hooks_id_seq TO ledger_app;
