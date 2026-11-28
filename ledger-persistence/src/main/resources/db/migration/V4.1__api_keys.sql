-- Ticket 04 (02 §2.11, 07 §4.3): API keys under the RLS template, and the SECURITY DEFINER
-- lookup that authentication uses before the tenant is known. Runs as ledger_owner.

CREATE TABLE ledger.api_keys (
  id           BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  tenant_id    TEXT NOT NULL REFERENCES ledger.tenants,
  api_key_id   TEXT NOT NULL UNIQUE,
  key_hash     TEXT NOT NULL UNIQUE,            -- bcrypt of the whole key
  key_prefix   VARCHAR(16) NOT NULL,            -- the key's first 16 characters
  name         TEXT NOT NULL,
  owner_id     TEXT NOT NULL,
  scopes       TEXT[] NOT NULL DEFAULT '{}',
  expires_at   TIMESTAMPTZ NOT NULL,
  created_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
  last_used_at TIMESTAMPTZ,
  is_revoked   BOOLEAN NOT NULL DEFAULT FALSE,
  revoked_at   TIMESTAMPTZ
);
CREATE INDEX api_keys_key_prefix_idx ON ledger.api_keys (key_prefix);
CREATE INDEX api_keys_tenant_owner_idx ON ledger.api_keys (tenant_id, owner_id);
SELECT ledger.apply_tenant_rls('ledger.api_keys');
GRANT SELECT, INSERT, UPDATE, DELETE ON ledger.api_keys TO ledger_app;
GRANT USAGE, SELECT ON SEQUENCE ledger.api_keys_id_seq TO ledger_app;

-- The function runs with its owner's rights. FORCE ROW LEVEL SECURITY applies to the owner too, so
-- the owner (ledger_owner, which also has BYPASSRLS) gets an explicit read-only policy: the lookup
-- keeps working even where the owner role was provisioned without BYPASSRLS. No other role is
-- covered by it, so every other access stays under tenant_isolation.
CREATE POLICY api_key_prefix_lookup ON ledger.api_keys FOR SELECT TO ledger_owner USING (true);

-- Candidates for a presented key, by prefix, across tenants; the caller verifies bcrypt and binds
-- the key's tenant. Returns the hash, so only the runtime role may execute it.
CREATE FUNCTION ledger.find_api_key_by_prefix(prefix TEXT) RETURNS SETOF ledger.api_keys
LANGUAGE sql STABLE SECURITY DEFINER
SET search_path = ledger, pg_temp
AS $$
  SELECT * FROM ledger.api_keys WHERE key_prefix = prefix ORDER BY id
$$;
REVOKE ALL ON FUNCTION ledger.find_api_key_by_prefix(TEXT) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION ledger.find_api_key_by_prefix(TEXT) TO ledger_app;
