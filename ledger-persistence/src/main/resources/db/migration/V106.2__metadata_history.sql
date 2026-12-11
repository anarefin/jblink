-- Jledger ticket 06 (Q4, spec Phase 2 item 2): every meta_data change of a ledger, balance or
-- transaction is versioned. A trigger writes one row per changed row: who (the app.actor session
-- setting, else the database role), when, the old and the new value. Read back through
-- GET /{ledgers|balances|transactions}/{id}/metadata/history. Runs as ledger_owner.
CREATE TABLE ledger.metadata_history (
  id          BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  tenant_id   TEXT NOT NULL REFERENCES ledger.tenants,
  entity_type TEXT NOT NULL,
  entity_id   TEXT NOT NULL,
  changed_by  TEXT NOT NULL,
  changed_at  TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
  old_value   JSONB,
  new_value   JSONB,
  CONSTRAINT metadata_history_entity_type CHECK (entity_type IN ('ledger', 'balance', 'transaction'))
);
CREATE INDEX metadata_history_entity_idx
  ON ledger.metadata_history (tenant_id, entity_type, entity_id, id);

-- The trigger runs as the writing role (ledger_app under RLS), so the row passes the same tenant
-- check as the change it records. TG_ARGV: entity type, id column.
CREATE FUNCTION ledger.record_metadata_history() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  INSERT INTO ledger.metadata_history
    (tenant_id, entity_type, entity_id, changed_by, old_value, new_value)
  VALUES
    (NEW.tenant_id, TG_ARGV[0], to_jsonb(NEW) ->> TG_ARGV[1],
     COALESCE(NULLIF(current_setting('app.actor', true), ''), current_user::text),
     OLD.meta_data, NEW.meta_data);
  RETURN NULL;
END
$$;
CREATE TRIGGER ledgers_metadata_history
  AFTER UPDATE OF meta_data ON ledger.ledgers
  FOR EACH ROW WHEN (OLD.meta_data IS DISTINCT FROM NEW.meta_data)
  EXECUTE FUNCTION ledger.record_metadata_history('ledger', 'ledger_id');
CREATE TRIGGER balances_metadata_history
  AFTER UPDATE OF meta_data ON ledger.balances
  FOR EACH ROW WHEN (OLD.meta_data IS DISTINCT FROM NEW.meta_data)
  EXECUTE FUNCTION ledger.record_metadata_history('balance', 'balance_id');
CREATE TRIGGER transactions_metadata_history
  AFTER UPDATE OF meta_data ON ledger.transactions
  FOR EACH ROW WHEN (OLD.meta_data IS DISTINCT FROM NEW.meta_data)
  EXECUTE FUNCTION ledger.record_metadata_history('transaction', 'transaction_id');

-- Append-only, for every role (ledger.guard_append_only is from V106.1).
CREATE TRIGGER metadata_history_append_only
  BEFORE UPDATE OR DELETE ON ledger.metadata_history
  FOR EACH ROW EXECUTE FUNCTION ledger.guard_append_only();
CREATE TRIGGER metadata_history_no_truncate
  BEFORE TRUNCATE ON ledger.metadata_history
  FOR EACH STATEMENT EXECUTE FUNCTION ledger.guard_append_only();

SELECT ledger.apply_tenant_rls('ledger.metadata_history');
GRANT SELECT, INSERT ON ledger.metadata_history TO ledger_app;
GRANT USAGE, SELECT ON SEQUENCE ledger.metadata_history_id_seq TO ledger_app;
REVOKE UPDATE, DELETE, TRUNCATE ON ledger.metadata_history FROM ledger_admin;
