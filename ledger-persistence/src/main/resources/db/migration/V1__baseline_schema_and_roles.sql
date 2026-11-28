-- Ticket 01 baseline (02 §3, A-9): the ledger schema and the three database roles. Business
-- tables are added by the tickets that own them, as new numbered migrations.
--
-- Flyway normally runs as ledger_owner (provisioned with LOGIN CREATEROLE BYPASSRLS before the
-- first migration). If it runs as a superuser instead, ledger_owner is created here.
--
-- Placeholders: ${app_password} (ledger_app), ${admin_password} (ledger_admin).

DO $$
BEGIN
  IF '${app_password}' = '' OR '${admin_password}' = '' THEN
    RAISE EXCEPTION 'Flyway placeholders app_password and admin_password must be set';
  END IF;

  IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'ledger_owner') THEN
    CREATE ROLE ledger_owner NOLOGIN CREATEROLE BYPASSRLS;
  END IF;

  -- Runtime role for the API and workers: subject to row-level security.
  IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'ledger_app') THEN
    CREATE ROLE ledger_app LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOBYPASSRLS;
  END IF;
  ALTER ROLE ledger_app WITH LOGIN NOBYPASSRLS PASSWORD '${app_password}';

  -- Platform-admin jobs only (cross-tenant maintenance, outbox relay, backups).
  IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'ledger_admin') THEN
    CREATE ROLE ledger_admin LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE BYPASSRLS;
  END IF;
  ALTER ROLE ledger_admin WITH LOGIN BYPASSRLS PASSWORD '${admin_password}';
END
$$;

-- No-op when Flyway already runs as ledger_owner. (The history table is not re-owned here: Flyway
-- holds a lock on it for the whole run.)
ALTER SCHEMA ledger OWNER TO ledger_owner;

GRANT USAGE ON SCHEMA ledger TO ledger_app, ledger_admin;
ALTER ROLE ledger_app SET search_path = ledger;
ALTER ROLE ledger_admin SET search_path = ledger;

-- ledger_admin reads and writes every table the owner creates. ledger_app gets explicit per-table
-- grants in the migration that creates each business table.
ALTER DEFAULT PRIVILEGES FOR ROLE ledger_owner IN SCHEMA ledger
  GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO ledger_admin;
ALTER DEFAULT PRIVILEGES FOR ROLE ledger_owner IN SCHEMA ledger
  GRANT USAGE, SELECT ON SEQUENCES TO ledger_admin;
