-- Ticket 08 (02 §2.7, §2.8; 01 §3.3 TXN-1..4; D-9, D-10, D-13). Runs as ledger_owner.
CREATE TABLE ledger.transactions (
  id                   BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY, -- apply order (ID-5)
  tenant_id            TEXT NOT NULL REFERENCES ledger.tenants,
  transaction_id       TEXT NOT NULL UNIQUE,
  parent_transaction   TEXT, -- no FK (Jblink parity; may reference bulk_ ids)
  source               TEXT REFERENCES ledger.balances (balance_id),
  destination          TEXT REFERENCES ledger.balances (balance_id),
  reference            TEXT NOT NULL,
  amount               NUMERIC NOT NULL,
  precise_amount       NUMERIC(78,0) NOT NULL,
  precision            BIGINT NOT NULL DEFAULT 1,
  currency             TEXT NOT NULL,
  description          TEXT,
  status               TEXT NOT NULL,
  hash                 TEXT,
  allow_overdraft      BOOLEAN NOT NULL DEFAULT FALSE,
  overdraft_limit      NUMERIC,
  inflight             BOOLEAN NOT NULL DEFAULT FALSE,
  atomic               BOOLEAN NOT NULL DEFAULT FALSE,
  created_at           TIMESTAMPTZ NOT NULL DEFAULT now(),
  effective_date       TIMESTAMPTZ NOT NULL,
  scheduled_for        TIMESTAMPTZ,
  inflight_expiry_date TIMESTAMPTZ,
  inflight_commit_date TIMESTAMPTZ,
  meta_data            JSONB NOT NULL DEFAULT '{}',
  chain_seq            BIGINT,
  chain_prev_hash      CHAR(64),
  chain_hash           CHAR(64),
  -- D-13: set by ticket 09 on the row carrying the client's reference; null elsewhere.
  request_fingerprint  BYTEA,
  CONSTRAINT txn_status CHECK
    (status IN ('QUEUED', 'SCHEDULED', 'APPLIED', 'INFLIGHT', 'VOID', 'REJECTED')),
  CONSTRAINT txn_precision_positive CHECK (precision >= 1),
  -- TXN-4, D-10: tenant-scoped.
  CONSTRAINT uq_txn_reference UNIQUE (tenant_id, reference),
  -- TXN-2.
  CONSTRAINT src_ne_dst CHECK (source IS DISTINCT FROM destination)
);

-- Ported from sql/1768315575.sql, 1780963200, 1781162329, 1770611011 (02 §2.7).
CREATE INDEX transactions_parent_status_idx ON ledger.transactions (parent_transaction, status);
CREATE INDEX transactions_parent_created_idx
  ON ledger.transactions (parent_transaction, created_at DESC);
CREATE INDEX transactions_tenant_status_idx ON ledger.transactions (tenant_id, status);
CREATE INDEX transactions_source_created_idx ON ledger.transactions (source, created_at);
CREATE INDEX transactions_destination_created_idx ON ledger.transactions (destination, created_at);
CREATE INDEX transactions_tenant_currency_created_idx
  ON ledger.transactions (tenant_id, currency, created_at DESC) INCLUDE (precision);
CREATE INDEX transactions_tenant_created_not_queued_idx
  ON ledger.transactions (tenant_id, created_at DESC) WHERE status <> 'QUEUED';
CREATE INDEX transactions_queued_created_idx
  ON ledger.transactions (created_at) WHERE status = 'QUEUED';
CREATE INDEX transactions_queued_source_idx
  ON ledger.transactions (source, currency, created_at) WHERE status = 'QUEUED';
CREATE INDEX transactions_queued_destination_idx
  ON ledger.transactions (destination, currency, created_at) WHERE status = 'QUEUED';
CREATE INDEX transactions_applied_source_idx
  ON ledger.transactions (source, id) WHERE status = 'APPLIED';
CREATE INDEX transactions_applied_destination_idx
  ON ledger.transactions (destination, id) WHERE status = 'APPLIED';
CREATE INDEX transactions_meta_data_idx ON ledger.transactions USING GIN (meta_data jsonb_path_ops);
CREATE INDEX transactions_queued_parent_idx
  ON ledger.transactions ((meta_data->>'QUEUED_PARENT_TRANSACTION'));
CREATE INDEX transactions_shadow_for_idx ON ledger.transactions ((meta_data->>'_shadow_for'));
CREATE UNIQUE INDEX transactions_chain_seq_idx
  ON ledger.transactions (chain_seq) WHERE chain_seq IS NOT NULL;
CREATE INDEX transactions_unchained_idx ON ledger.transactions (id) WHERE chain_seq IS NULL;

-- TXN-1 (port of prevent_transaction_update, sql/1781162328.sql): every column except meta_data
-- and the chain columns is immutable, compared NULL-safely; a delete always fails.
CREATE FUNCTION ledger.transactions_guard_immutable() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'DELETE' THEN
    RAISE EXCEPTION 'transaction % cannot be deleted', OLD.transaction_id
      USING ERRCODE = 'check_violation';
  END IF;
  IF (to_jsonb(NEW) - ARRAY['meta_data', 'chain_seq', 'chain_prev_hash', 'chain_hash'])
       IS DISTINCT FROM
     (to_jsonb(OLD) - ARRAY['meta_data', 'chain_seq', 'chain_prev_hash', 'chain_hash']) THEN
    RAISE EXCEPTION
      'transaction % is immutable: only meta_data and the chain columns can change',
      OLD.transaction_id
      USING ERRCODE = 'check_violation';
  END IF;
  RETURN NEW;
END
$$;
CREATE TRIGGER transactions_guard_immutable
  BEFORE UPDATE OR DELETE ON ledger.transactions
  FOR EACH ROW EXECUTE FUNCTION ledger.transactions_guard_immutable();

SELECT ledger.apply_tenant_rls('ledger.transactions');
GRANT SELECT, INSERT, UPDATE ON ledger.transactions TO ledger_app;
GRANT USAGE, SELECT ON SEQUENCE ledger.transactions_id_seq TO ledger_app;

-- 02 §2.8 (port of sql/1742100059.sql): an audit row for every insert and update.
CREATE TABLE ledger.transaction_journal (
  id             BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  tenant_id      TEXT NOT NULL,
  transaction_id TEXT NOT NULL,
  action_type    TEXT NOT NULL,
  client_addr    INET,
  backend_pid    INT,
  timestamp      TIMESTAMPTZ NOT NULL DEFAULT now(),
  old_data       JSONB,
  new_data       JSONB,
  succeeded      BOOLEAN,
  CONSTRAINT journal_action_type CHECK (action_type IN ('INSERT', 'UPDATE', 'DELETE'))
);
CREATE INDEX transaction_journal_transaction_idx
  ON ledger.transaction_journal (transaction_id, id);

CREATE FUNCTION ledger.transactions_journal() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  INSERT INTO ledger.transaction_journal
    (tenant_id, transaction_id, action_type, client_addr, backend_pid, old_data, new_data,
     succeeded)
  VALUES
    (NEW.tenant_id, NEW.transaction_id, TG_OP, inet_client_addr(), pg_backend_pid(),
     CASE WHEN TG_OP = 'UPDATE' THEN to_jsonb(OLD) END, to_jsonb(NEW), TRUE);
  RETURN NULL;
END
$$;
CREATE TRIGGER transactions_journal
  AFTER INSERT OR UPDATE ON ledger.transactions
  FOR EACH ROW EXECUTE FUNCTION ledger.transactions_journal();

-- The trigger runs as the writing role, so the journal row passes the same RLS check.
SELECT ledger.apply_tenant_rls('ledger.transaction_journal');
GRANT SELECT, INSERT ON ledger.transaction_journal TO ledger_app;
GRANT USAGE, SELECT ON SEQUENCE ledger.transaction_journal_id_seq TO ledger_app;
