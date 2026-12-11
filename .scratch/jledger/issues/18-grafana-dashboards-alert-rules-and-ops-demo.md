# 18: Grafana dashboards, alert rules and ops demo

**What to build:** An operator running `docker compose --profile monitoring up` gets Grafana dashboards and Prometheus alert rules routed through Alertmanager, covering ledger health end to end. A scripted laptop demo shows the whole operability story. This closes Phase 5 (source: Q9, Phase 5 item 3 and gate).

**Blocked by:** 12: Daily self-reconciliation job; 13: CDC profile: Debezium outbox router to Kafka; 15: Convert to hot and shard rebalancer; 17: Per-tenant EOD snapshots, integrity check, CSV export and retention policy

**Status:** ready-for-agent

- [ ] Grafana dashboards (provisioned from the ops folder) have panels for TPS, p99 latency (sync and queued end-to-end), queue lag, DLQ size, outbox lag, CDC lag, lock contention, shard skew, self-recon drift, chain-verify status and EOD integrity status, all from existing ledger metrics (any missing metric is added).
- [ ] Prometheus alert rules cover: self-recon drift > 0, chain verify failed, EOD integrity failed, DLQ growing, queue/outbox/CDC lag above threshold, and p99 above SLO (sync 150 ms, queued 2 s). Each rule has a summary and a runbook note.
- [ ] Compose profile `monitoring` includes Alertmanager wired to Prometheus, with a local receiver suitable for demos (e.g. a webhook-logger or UI only).
- [ ] A rule-test file (`promtool test rules`) covers each alert.
- [ ] **Phase 5 gate:** a documented demo script in the run-and-test guide works on a laptop: start compose with monitoring, post traffic, view the dashboards, trigger an alert (e.g. drift injected, self-recon cron set to every minute), run EOD with an integrity pass, and export to MinIO. Each step has its expected result.
- [ ] CHANGELOG line; README updated.
