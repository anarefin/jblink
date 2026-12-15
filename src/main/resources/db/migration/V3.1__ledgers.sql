-- Ticket 03 (02 §2.2; 07 §2): the first business table, ledgers. Runs as ledger_owner.

-- 02 §2.2. The general ledger is stored as 'general_ledger_id'.
CREATE TABLE ledger.ledgers (
  id         BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  ledger_id  TEXT NOT NULL UNIQUE,
  name       TEXT NOT NULL,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  meta_data  JSONB NOT NULL DEFAULT '{}'
);
CREATE INDEX ledgers_created_at_idx ON ledger.ledgers (created_at DESC);
GRANT SELECT, INSERT, UPDATE, DELETE ON ledger.ledgers TO ledger_app;
GRANT USAGE, SELECT ON SEQUENCE ledger.ledgers_id_seq TO ledger_app;

-- 02 §4, ID-3: the general ledger exists from the start.
INSERT INTO ledger.ledgers (ledger_id, name) VALUES ('general_ledger_id', 'General Ledger');
