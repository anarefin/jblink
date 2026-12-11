-- Provisioning step run once by the cluster superuser, before Flyway (mirrors
-- ops/postgres/init/01-ledger-owner.sh used by docker compose). ledger_owner runs Flyway; the
-- V1 baseline then creates ledger_app.
DO $$
BEGIN
  IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'ledger_owner') THEN
    CREATE ROLE ledger_owner LOGIN CREATEROLE PASSWORD '${owner_password}';
  END IF;
END
$$;
ALTER DATABASE ${database} OWNER TO ledger_owner;
