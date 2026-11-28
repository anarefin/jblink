-- Ticket 13 (02 §2.15, 04 §3.2, §8; D-2, CG-3, CG-5). Runs as ledger_owner.
-- The transactional outbox: an event row commits in the same database transaction as the ledger
-- change that caused it, and is delivered after commit (fast path) or by the relay.
CREATE TABLE ledger.outbox_events (
  id              BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY, -- dispatch order
  tenant_id       TEXT NOT NULL REFERENCES ledger.tenants,
  event_type      TEXT NOT NULL,
  aggregate_type  TEXT NOT NULL,
  aggregate_id    TEXT NOT NULL,
  dedup_key       TEXT,
  payload         JSONB NOT NULL,
  status          TEXT NOT NULL DEFAULT 'pending',
  attempts        INT NOT NULL DEFAULT 0,
  max_attempts    INT NOT NULL DEFAULT 5,
  next_attempt_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  locked_until    TIMESTAMPTZ,
  last_error      TEXT,
  created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
  processed_at    TIMESTAMPTZ,
  CONSTRAINT outbox_event_type CHECK
    (event_type IN ('ENQUEUE', 'WEBHOOK', 'INDEX', 'HOOK', 'LINEAGE', 'MONITOR_EVAL')),
  CONSTRAINT outbox_status CHECK (status IN ('pending', 'processing', 'completed', 'failed')),
  CONSTRAINT outbox_attempts CHECK (attempts >= 0 AND max_attempts >= 1)
);

-- A dedup key is unique per tenant and type while the event is not yet delivered.
CREATE UNIQUE INDEX outbox_events_dedup_idx
  ON ledger.outbox_events (tenant_id, event_type, dedup_key)
  WHERE dedup_key IS NOT NULL AND status <> 'completed';
-- The relay claim (04 §8).
CREATE INDEX outbox_events_due_idx
  ON ledger.outbox_events (next_attempt_at, id) WHERE status IN ('pending', 'processing');
CREATE INDEX outbox_events_failed_idx ON ledger.outbox_events (status) WHERE status = 'failed';
-- The retention purge.
CREATE INDEX outbox_events_completed_idx
  ON ledger.outbox_events (processed_at) WHERE status = 'completed';

-- Requests write events as ledger_app under RLS; the relay runs as ledger_admin (BYPASSRLS).
SELECT ledger.apply_tenant_rls('ledger.outbox_events');
GRANT SELECT, INSERT ON ledger.outbox_events TO ledger_app;
GRANT USAGE, SELECT ON SEQUENCE ledger.outbox_events_id_seq TO ledger_app;
