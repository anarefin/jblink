-- Ticket 01 baseline (02 §3, A-9): the ledger schema and the database roles. Business tables are
-- added by the tickets that own them, as new numbered migrations.
--
-- Flyway normally runs as ledger_owner (provisioned with LOGIN CREATEROLE before the first
-- migration). If it runs as a superuser instead, ledger_owner is created here.
--
-- Placeholder: ${app_password} (ledger_app).

DO $$
BEGIN
  IF '${app_password}' = '' THEN
    RAISE EXCEPTION 'Flyway placeholder app_password must be set';
  END IF;

  IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'ledger_owner') THEN
    CREATE ROLE ledger_owner NOLOGIN CREATEROLE;
  END IF;

  -- Runtime role for the API and workers.
  IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'ledger_app') THEN
    CREATE ROLE ledger_app LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE;
  END IF;
  ALTER ROLE ledger_app WITH LOGIN PASSWORD '${app_password}';
END
$$;

-- No-op when Flyway already runs as ledger_owner. (The history table is not re-owned here: Flyway
-- holds a lock on it for the whole run.)
ALTER SCHEMA ledger OWNER TO ledger_owner;

-- ledger_app gets explicit per-table grants in the migration that creates each business table.
GRANT USAGE ON SCHEMA ledger TO ledger_app;
ALTER ROLE ledger_app SET search_path = ledger;
