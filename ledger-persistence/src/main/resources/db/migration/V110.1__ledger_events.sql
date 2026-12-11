-- Jledger ticket 10 (Q13, spec Phase 3 item 1, D-110.1): the immutable event log that replaces
-- webhooks. Every event is written in the database transaction of the change it reports, with a
-- per-tenant, gap-free seq taken from ledger_event_counters in that same transaction: a rolled-back
-- change leaves neither an event nor a used seq. Products read it with GET /events?after=<seq>.
-- Retention is at least seven years: monthly partitions, no deletes. Runs as ledger_owner.

-- The per-tenant counter. Its row is locked from the moment a transaction takes a seq until it
-- commits, so seq order is also commit order within a tenant.
CREATE TABLE ledger.ledger_event_counters (
  tenant_id TEXT PRIMARY KEY REFERENCES ledger.tenants,
  last_seq  BIGINT NOT NULL,
  CONSTRAINT ledger_event_counters_last_seq CHECK (last_seq >= 0)
);
SELECT ledger.apply_tenant_rls('ledger.ledger_event_counters');
GRANT SELECT, INSERT, UPDATE ON ledger.ledger_event_counters TO ledger_app;

CREATE TABLE ledger.ledger_events (
  id             BIGINT GENERATED ALWAYS AS IDENTITY,
  event_id       UUID NOT NULL,
  tenant_id      TEXT NOT NULL REFERENCES ledger.tenants,
  seq            BIGINT NOT NULL,
  type           TEXT NOT NULL,
  aggregate_type TEXT NOT NULL,
  aggregate_id   TEXT NOT NULL,
  payload        JSONB NOT NULL,           -- the snapshot at commit
  occurred_at    TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
  CONSTRAINT ledger_events_pkey PRIMARY KEY (id, occurred_at),
  CONSTRAINT ledger_events_seq_positive CHECK (seq > 0)
) PARTITION BY RANGE (occurred_at);
-- The feed reads (tenant_id, seq) ranges; the type filter rides along.
CREATE INDEX ledger_events_tenant_seq_idx ON ledger.ledger_events (tenant_id, seq);
CREATE INDEX ledger_events_tenant_type_seq_idx ON ledger.ledger_events (tenant_id, type, seq);

-- A partitioned table cannot have a unique index without its partition key, so this plain table
-- carries the per-tenant uniqueness of seq and of the writer's dedup key (a replayed write of the
-- same event is recorded once).
CREATE TABLE ledger.ledger_event_keys (
  tenant_id  TEXT NOT NULL REFERENCES ledger.tenants,
  dedup_key  TEXT NOT NULL,
  seq        BIGINT NOT NULL,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  CONSTRAINT ledger_event_keys_pkey PRIMARY KEY (tenant_id, dedup_key),
  CONSTRAINT ledger_event_keys_tenant_seq UNIQUE (tenant_id, seq)
);
SELECT ledger.apply_tenant_rls('ledger.ledger_event_keys');
GRANT SELECT, INSERT ON ledger.ledger_event_keys TO ledger_app;

-- The default partition catches a row whose month has no partition yet, so a write never fails.
CREATE TABLE ledger.ledger_events_default PARTITION OF ledger.ledger_events DEFAULT;

-- Creates the monthly partitions from the current month through months_ahead months ahead, if
-- missing. Idempotent; SECURITY DEFINER so ledger_app (start-up) and the worker's daily schedule
-- can run it without owning the table.
CREATE FUNCTION ledger.ensure_ledger_events_partitions(months_ahead INT DEFAULT 3)
RETURNS INT
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, ledger AS $$
DECLARE
  first_month DATE := date_trunc('month', now() AT TIME ZONE 'UTC')::date;
  m DATE;
  part TEXT;
  created INT := 0;
BEGIN
  FOR i IN 0 .. GREATEST(months_ahead, 0) LOOP
    m := (first_month + make_interval(months => i))::date;
    part := format('ledger_events_%s', to_char(m, 'YYYY_MM'));
    IF to_regclass('ledger.' || part) IS NULL THEN
      BEGIN
        EXECUTE format(
          'CREATE TABLE ledger.%I PARTITION OF ledger.ledger_events'
          ' FOR VALUES FROM (%L) TO (%L)',
          part,
          (m::timestamp AT TIME ZONE 'UTC'),
          ((m + interval '1 month')::timestamp AT TIME ZONE 'UTC'));
        created := created + 1;
      EXCEPTION WHEN duplicate_table THEN
        NULL; -- another node created it first
      END;
    END IF;
  END LOOP;
  RETURN created;
END
$$;
REVOKE ALL ON FUNCTION ledger.ensure_ledger_events_partitions(INT) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION ledger.ensure_ledger_events_partitions(INT) TO ledger_app, ledger_admin;
SELECT ledger.ensure_ledger_events_partitions(12);

-- Append-only, for every role (ledger.guard_append_only is from V106.1). Triggers on the parent
-- are cloned onto every partition, present and future.
CREATE TRIGGER ledger_events_append_only
  BEFORE UPDATE OR DELETE ON ledger.ledger_events
  FOR EACH ROW EXECUTE FUNCTION ledger.guard_append_only();
CREATE TRIGGER ledger_events_no_truncate
  BEFORE TRUNCATE ON ledger.ledger_events
  FOR EACH STATEMENT EXECUTE FUNCTION ledger.guard_append_only();
CREATE TRIGGER ledger_event_keys_append_only
  BEFORE UPDATE OR DELETE ON ledger.ledger_event_keys
  FOR EACH ROW EXECUTE FUNCTION ledger.guard_append_only();

SELECT ledger.apply_tenant_rls('ledger.ledger_events');
GRANT SELECT, INSERT ON ledger.ledger_events TO ledger_app;
GRANT USAGE, SELECT ON SEQUENCE ledger.ledger_events_id_seq TO ledger_app;
GRANT SELECT ON ledger.ledger_events TO ledger_admin;
REVOKE UPDATE, DELETE, TRUNCATE ON ledger.ledger_events, ledger.ledger_event_keys
  FROM ledger_app, ledger_admin;
