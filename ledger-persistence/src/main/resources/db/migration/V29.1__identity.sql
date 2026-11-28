-- Ticket 29 (02 §2.3, §3; 07 §8; 08 §7): identities under the RLS template, and the balances
-- foreign key that ticket 07 left out (ruling 3). Runs as ledger_owner.

-- first_name and last_name are nullable so organisation identities work. Tokenized values are
-- stored in the same TEXT columns (base64 or FPT:<visible>:<token>); meta_data.tokenized_fields
-- records which ones.
CREATE TABLE ledger.identity (
  id                BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  tenant_id         TEXT NOT NULL REFERENCES ledger.tenants,
  identity_id       TEXT NOT NULL UNIQUE,
  identity_type     TEXT,
  first_name        TEXT,
  last_name         TEXT,
  other_names       TEXT,
  gender            TEXT,
  dob               DATE,
  email_address     TEXT,
  phone_number      TEXT,
  nationality       TEXT,
  organization_name TEXT,
  category          TEXT,
  street            TEXT,
  country           TEXT,
  state             TEXT,
  post_code         TEXT,
  city              TEXT,
  created_at        TIMESTAMPTZ NOT NULL DEFAULT now(),
  meta_data         JSONB NOT NULL DEFAULT '{}'
);
CREATE INDEX identity_tenant_created_at_idx ON ledger.identity (tenant_id, created_at DESC);
CREATE INDEX identity_tenant_country_created_at_idx
  ON ledger.identity (tenant_id, country, created_at DESC);
SELECT ledger.apply_tenant_rls('ledger.identity');
-- 08 §7: identities are hard-deleted.
GRANT SELECT, INSERT, UPDATE, DELETE ON ledger.identity TO ledger_app;
GRANT USAGE, SELECT ON SEQUENCE ledger.identity_id_seq TO ledger_app;

-- Ruling 3. A referenced identity cannot be deleted (08 §7: the service answers 409 GEN_CONFLICT).
-- Foreign-key checks bypass RLS, so the service also checks the identity under RLS before a
-- balance names it.
ALTER TABLE ledger.balances
  ADD CONSTRAINT balances_identity_id_fkey
  FOREIGN KEY (identity_id) REFERENCES ledger.identity (identity_id);
