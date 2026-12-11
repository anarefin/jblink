-- Ticket 32 (02 §2.10, §4; 03 §13; Jblink sql/1781162328.sql). Runs as ledger_owner.
-- One tamper-evident hash chain per chain_key (the ledger has one, 'global'): chain_state is its
-- bookmark (the sealed length and head), locked FOR UPDATE by every sealing batch so concurrent
-- sealers serialise.
CREATE TABLE ledger.chain_state (
  chain_key    TEXT NOT NULL DEFAULT 'global',
  last_seq     BIGINT NOT NULL DEFAULT 0,
  head_hash    CHAR(64) NOT NULL DEFAULT repeat('0', 64),
  genesis_hash CHAR(64) NOT NULL DEFAULT repeat('0', 64),
  genesis_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
  CONSTRAINT chain_state_pkey PRIMARY KEY (chain_key),
  CONSTRAINT chain_state_last_seq_non_negative CHECK (last_seq >= 0)
);
GRANT SELECT, INSERT, UPDATE ON ledger.chain_state TO ledger_app;

-- 02 §4: the chain starts at genesis (the sealer also creates a missing row before sealing).
INSERT INTO ledger.chain_state (chain_key) VALUES ('global') ON CONFLICT DO NOTHING;

-- The sealer's scan (chain_seq IS NULL, id order) is served by V8.1's transactions_unchained_idx,
-- and chain_seq uniqueness by V8.1's transactions_chain_seq_idx.
