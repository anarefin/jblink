# 09: Tenant timezone, default-tenant bootstrap and env mapping

**What to build:** Each tenant has a timezone (default `Asia/Dhaka`) that later daily jobs (self-recon, EOD) use. A single-tenant deployment (MFS) can bootstrap its `default` tenant's name and timezone from `JBLINK_DEFAULT_TENANT_*` env vars, and operators can size DB/Redis pools and queue workers from env vars. Unsupported legacy vars are formally dropped (source: Q1, Q9, Q11, Phase 5 items 1 and 4).

**Blocked by:** 03: Remove hooks and webhooks; 05: Remove identities, tokenization and KMS (both reshape the tenant API and columns this ticket touches)

**Status:** ready-for-agent

- [ ] A migration adds `tenants.timezone` (IANA zone ID, NOT NULL, default `Asia/Dhaka`) to existing rows.
- [ ] WHEN a tenant is created or updated with `timezone` THE SYSTEM SHALL validate it as an IANA zone ID and store it; an invalid zone → 400 with a documented error code; the tenant response always includes `timezone`.
- [ ] The frontend admin tenant form shows and edits timezone, with an explanation of what it controls.
- [ ] `JBLINK_DEFAULT_TENANT_NAME` and `JBLINK_DEFAULT_TENANT_TIMEZONE` map to the tenancy bootstrap properties; the auto-bootstrapped default tenant gets them.
- [ ] The Jblink environment post-processor maps DB pool size/timeouts, Redis pool size and QUEUE_* sizing (worker count, batch size, etc.) to their Spring properties, with a unit test per mapping.
- [ ] The Slack appender, cloud DSN and SSL/telemetry env vars are formally dropped: a D-number, a migration-doc row, and README/compose cleanup. If one is set, it is ignored with one WARN at start-up.
- [ ] README and `docker-compose.yaml` document the new vars; CHANGELOG lines added.
- [ ] `./gradlew build`, Newman + coverage, Playwright and docs drift build green.
