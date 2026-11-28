-- Ticket 32 (02 §2.10, §4; 03 §13; Jblink sql/1781162328.sql). Runs as ledger_owner.
-- One tamper-evident hash chain per tenant: chain_state is its bookmark (the sealed length and
-- head), locked FOR UPDATE by every sealing batch so concurrent sealers serialise per tenant.
CREATE TABLE ledger.chain_state (
  tenant_id    TEXT NOT NULL REFERENCES ledger.tenants,
  chain_key    TEXT NOT NULL DEFAULT 'global',
  last_seq     BIGINT NOT NULL DEFAULT 0,
  head_hash    CHAR(64) NOT NULL DEFAULT repeat('0', 64),
  genesis_hash CHAR(64) NOT NULL DEFAULT repeat('0', 64),
  genesis_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
  PRIMARY KEY (tenant_id, chain_key),
  CONSTRAINT chain_state_last_seq_non_negative CHECK (last_seq >= 0)
);

SELECT ledger.apply_tenant_rls('ledger.chain_state');
GRANT SELECT, INSERT, UPDATE ON ledger.chain_state TO ledger_app;

-- 02 §4: every tenant created before this migration gets its genesis row (new tenants are seeded
-- by the tenant service; the sealer also creates a missing row before sealing).
INSERT INTO ledger.chain_state (tenant_id) SELECT tenant_id FROM ledger.tenants
ON CONFLICT DO NOTHING;

-- V8.1 made chain_seq unique across all tenants, but each tenant's chain starts at 1.
DROP INDEX ledger.transactions_chain_seq_idx;
CREATE UNIQUE INDEX transactions_tenant_chain_seq_idx
  ON ledger.transactions (tenant_id, chain_seq) WHERE chain_seq IS NOT NULL;
-- The sealer's scan under RLS (tenant_id = app.tenant_id, chain_seq IS NULL, id order).
CREATE INDEX transactions_tenant_unchained_idx
  ON ledger.transactions (tenant_id, id) WHERE chain_seq IS NULL;
