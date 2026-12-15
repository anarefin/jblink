-- Jledger fix pass B (tickets 12 and 17): the self-reconciliation's last scheduled fire. The job
-- used to start its window at worker start-up, so a fire while every worker was down was never
-- run. Each scheduled run now records its fire here in its own transaction; a worker starts its
-- window at that fire (or at start-up when there is none), so a missed fire runs once after a
-- restart. A single row. Runs as ledger_owner.
CREATE TABLE ledger.self_recon_last_fire (
  id         BOOLEAN PRIMARY KEY DEFAULT TRUE CONSTRAINT self_recon_last_fire_single_row CHECK (id),
  last_fire  TIMESTAMPTZ NOT NULL,
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
GRANT SELECT, INSERT, UPDATE ON ledger.self_recon_last_fire TO ledger_app;
