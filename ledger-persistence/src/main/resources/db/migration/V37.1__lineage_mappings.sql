-- Ticket 37 (02 §2.14, 08 §6): which funding providers' money a lineage-tracked balance holds, one
-- row per (balance, provider), under the RLS template. Runs as ledger_owner.
--
-- created_at orders the providers for FIFO / LIFO allocation; an upsert keeps it. shadow and
-- aggregate balances live in the tenant's general ledger (@{provider}_{identity}_lineage and
-- @{identity}_lineage). identity_id references ledger.identity (ticket 29).
CREATE TABLE ledger.lineage_mappings (
  id                   BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  tenant_id            TEXT NOT NULL REFERENCES ledger.tenants,
  balance_id           TEXT NOT NULL REFERENCES ledger.balances (balance_id) ON DELETE CASCADE,
  provider             TEXT NOT NULL,
  shadow_balance_id    TEXT NOT NULL REFERENCES ledger.balances (balance_id) ON DELETE CASCADE,
  aggregate_balance_id TEXT NOT NULL REFERENCES ledger.balances (balance_id) ON DELETE CASCADE,
  identity_id          TEXT NOT NULL REFERENCES ledger.identity (identity_id) ON DELETE CASCADE,
  created_at           TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
  CONSTRAINT uq_lineage_mapping_balance_provider UNIQUE (balance_id, provider)
);
CREATE INDEX lineage_mappings_shadow_idx ON ledger.lineage_mappings (shadow_balance_id);
SELECT ledger.apply_tenant_rls('ledger.lineage_mappings');
GRANT SELECT, INSERT, UPDATE, DELETE ON ledger.lineage_mappings TO ledger_app;
GRANT USAGE, SELECT ON SEQUENCE ledger.lineage_mappings_id_seq TO ledger_app;

-- The lineage processor waits for earlier unfinished LINEAGE events of a balance (08 §6), found
-- by the balance ids in their payload.
CREATE INDEX outbox_events_lineage_pending_idx
  ON ledger.outbox_events ((payload->>'source_balance_id'), (payload->>'destination_balance_id'), id)
  WHERE event_type = 'LINEAGE' AND status IN ('pending', 'processing');
