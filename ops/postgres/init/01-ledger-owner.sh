#!/usr/bin/env bash
# Runs once, as the cluster superuser, when the postgres container initialises an empty data
# directory. Creates ledger_owner, the role that runs Flyway and owns the ledger schema; the V1
# baseline migration then creates ledger_app (runtime, subject to RLS) and ledger_admin (BYPASSRLS).
# BYPASSRLS lets ledger_owner create the BYPASSRLS ledger_admin role (PostgreSQL 16+).
set -euo pipefail

: "${LEDGER_OWNER_PASSWORD:?LEDGER_OWNER_PASSWORD must be set}"

psql -v ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname "$POSTGRES_DB" \
  -v owner_password="$LEDGER_OWNER_PASSWORD" <<'SQL'
SELECT format('CREATE ROLE ledger_owner LOGIN CREATEROLE BYPASSRLS PASSWORD %L', :'owner_password')
WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'ledger_owner')
\gexec
SELECT format('ALTER DATABASE %I OWNER TO ledger_owner', current_database())
\gexec
SQL
