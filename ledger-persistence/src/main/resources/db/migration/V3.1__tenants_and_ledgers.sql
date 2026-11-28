-- Ticket 03 (02 §2.1, §2.2, §3; 07 §1, §2): tenants, the row-level-security template, and the
-- first business table (ledgers) under it. Runs as ledger_owner.

-- 02 §2.1. Not under RLS: only ledger_admin (the platform-admin role) can reach it. ledger_admin
-- gets SELECT/INSERT/UPDATE/DELETE through the V1 default privileges.
CREATE TABLE ledger.tenants (
  tenant_id            TEXT PRIMARY KEY,
  name                 TEXT NOT NULL,
  status               TEXT NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'SUSPENDED')),
  master_key_hash      TEXT,
  webhook_url          TEXT,
  webhook_secret       TEXT,
  webhook_headers      JSONB NOT NULL DEFAULT '{}',
  tokenization_key_ref TEXT,
  settings             JSONB NOT NULL DEFAULT '{}',
  created_at           TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX tenants_created_at_idx ON ledger.tenants (created_at DESC);
REVOKE ALL ON ledger.tenants FROM PUBLIC, ledger_app;

-- 02 §3: the RLS template every business table gets. Fail closed: with app.tenant_id unset (NULL)
-- or reset to '' no row matches, and an insert without a tenant fails the tenants foreign key.
-- Later migrations call it as: SELECT ledger.apply_tenant_rls('ledger.<table>');
CREATE FUNCTION ledger.apply_tenant_rls(target regclass) RETURNS void
LANGUAGE plpgsql AS $$
BEGIN
  EXECUTE format('ALTER TABLE %s ENABLE ROW LEVEL SECURITY', target);
  EXECUTE format('ALTER TABLE %s FORCE ROW LEVEL SECURITY', target);
  EXECUTE format(
    'CREATE POLICY tenant_isolation ON %s'
    ' USING (tenant_id = current_setting(''app.tenant_id'', true))'
    ' WITH CHECK (tenant_id = current_setting(''app.tenant_id'', true))',
    target);
  EXECUTE format(
    'ALTER TABLE %s ALTER COLUMN tenant_id SET DEFAULT current_setting(''app.tenant_id'', true)',
    target);
END
$$;
REVOKE ALL ON FUNCTION ledger.apply_tenant_rls(regclass) FROM PUBLIC;

-- 02 §2.2. The general ledger is stored as 'general_ledger_id:<tenant_id>'.
CREATE TABLE ledger.ledgers (
  id         BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  tenant_id  TEXT NOT NULL REFERENCES ledger.tenants,
  ledger_id  TEXT NOT NULL UNIQUE,
  name       TEXT NOT NULL,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  meta_data  JSONB NOT NULL DEFAULT '{}'
);
CREATE INDEX ledgers_tenant_created_at_idx ON ledger.ledgers (tenant_id, created_at DESC);
SELECT ledger.apply_tenant_rls('ledger.ledgers');
GRANT SELECT, INSERT, UPDATE, DELETE ON ledger.ledgers TO ledger_app;
GRANT USAGE, SELECT ON SEQUENCE ledger.ledgers_id_seq TO ledger_app;
