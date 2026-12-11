-- Jledger ticket 13 (Q13, spec Phase 3 items 4-5, D-113.1): change data capture of the event log.
-- Debezium (docker compose --profile cdc) reads ledger_events through the logical replication
-- publication jblink_cdc_events and routes each row to Kafka with its Outbox Event Router. The app
-- writes nothing extra. Runs as ledger_owner.

-- The replication role. ops/postgres/init/02-jblink-cdc.sh creates it LOGIN REPLICATION BYPASSRLS
-- (only a superuser can grant REPLICATION). Where it is missing it is created here without login,
-- so the grants below always apply; a superuser enables it later with
--   ALTER ROLE jblink_cdc LOGIN REPLICATION BYPASSRLS PASSWORD '...';
DO $$
BEGIN
  IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'jblink_cdc') THEN
    CREATE ROLE jblink_cdc NOLOGIN;
  END IF;
END
$$;

-- Debezium's initial snapshot reads the partitioned root; SELECT on the root covers its partitions.
-- The role bypasses RLS and so sees every tenant: consumers filter on tenant_id.
GRANT USAGE ON SCHEMA ledger TO jblink_cdc;
GRANT SELECT ON ledger.ledger_events TO jblink_cdc;

-- Only ledger_events, only inserts (the table is append-only). publish_via_partition_root makes
-- rows of every monthly partition, present and future, arrive as ledger.ledger_events, so
-- Debezium needs no per-partition configuration. Harmless where wal_level is not logical.
CREATE PUBLICATION jblink_cdc_events FOR TABLE ledger.ledger_events
  WITH (publish = 'insert', publish_via_partition_root = true);
