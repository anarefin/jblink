-- Ticket 39 (08 §9): pg_dump runs as ledger_admin and must read every table in the schema. The V1
-- default privileges cover tables created after V1, but not Flyway's own history table, which
-- exists before V1 runs. Grant read access on everything that exists now; later tables still get
-- it from the V1 default privileges.
GRANT SELECT ON ALL TABLES IN SCHEMA ledger TO ledger_admin;
GRANT SELECT ON ALL SEQUENCES IN SCHEMA ledger TO ledger_admin;
