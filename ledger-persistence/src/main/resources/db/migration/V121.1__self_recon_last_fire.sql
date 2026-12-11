-- Jledger fix pass B (tickets 12 and 17): the self-reconciliation's last scheduled fire per
-- tenant. The job used to start its window at worker start-up, so a fire while every worker was
-- down was never run. Each scheduled run now records its fire here in its own transaction; a
-- worker starts each tenant's window at that fire (or at the tenant's creation), so a missed fire
-- runs once after a restart. Runs as ledger_owner.
CREATE TABLE ledger.self_recon_last_fire (
  tenant_id  TEXT PRIMARY KEY REFERENCES ledger.tenants,
  last_fire  TIMESTAMPTZ NOT NULL,
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
SELECT ledger.apply_tenant_rls('ledger.self_recon_last_fire');
GRANT SELECT, INSERT, UPDATE ON ledger.self_recon_last_fire TO ledger_app;
GRANT SELECT ON ledger.self_recon_last_fire TO ledger_admin;
