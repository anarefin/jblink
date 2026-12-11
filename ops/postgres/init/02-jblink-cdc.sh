#!/usr/bin/env bash
# Jledger 13 (D-113.1): the Debezium replication role for `docker compose --profile cdc`. Runs once,
# as the cluster superuser, on an empty data directory (before the Flyway migrations). Only a
# superuser may grant REPLICATION, so the role is made here; migration V113.1 grants it SELECT on
# ledger.ledger_events and creates the publication jblink_cdc_events.
#
# jblink_cdc is BYPASSRLS: it reads every tenant's events. Kafka consumers must filter on tenant_id.
# Skipped when JBLINK_CDC_PASSWORD is unset or empty.
set -euo pipefail

if [ -z "${JBLINK_CDC_PASSWORD:-}" ]; then
  echo "JBLINK_CDC_PASSWORD not set: no jblink_cdc replication role"
  exit 0
fi

psql -v ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname "$POSTGRES_DB" \
  -v cdc_password="$JBLINK_CDC_PASSWORD" <<'SQL'
SELECT format('CREATE ROLE jblink_cdc LOGIN REPLICATION BYPASSRLS PASSWORD %L', :'cdc_password')
WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'jblink_cdc')
\gexec
SQL
