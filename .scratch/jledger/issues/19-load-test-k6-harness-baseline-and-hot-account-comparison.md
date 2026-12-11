# 19: Load test: k6 harness, laptop baseline and hot-account comparison

**What to build:** Once all functionality is in, a developer can run a k6 load suite against the laptop compose stack. The suite records a performance baseline and proves that sharded hot accounts remove the single-row bottleneck (≥5× throughput on hot-account scenarios versus unsharded), with every ledger invariant holding under load. This is the Phase 4 gate, deliberately run last (source: Q5/Q12a, Q16, Phase 4 item 6 and gate).

**Blocked by:** 02: Remove lineage and backup; 08: Invariant property tests and chaos tests; 11: Remaining event writers; 16: Clearing-batch and FX paired-legs patterns; 18: Grafana dashboards, alert rules and ops demo (together with their upstream tickets, this covers every other ticket)

**Status:** ready-for-agent

- [ ] A new `load-tests/` folder holds k6 scenarios: P2P transfers, cash-in, a fee hot account (all credits), a salary batch (clearing-batch pattern), and a mixed profile targeting 3K TPS sustained with 6K bursts. The scenarios are parameterised by env (target URL, tenant key, rates, duration).
- [ ] Compose profile `loadtest` runs k6 against the stack. k6 output goes to Prometheus/Grafana (the monitoring profile) or to a summary file.
- [ ] Each hot-account scenario runs twice, once against an unsharded and once against a sharded balance (default 32 shards).
- [ ] After each run, the ticket 08 invariant checker runs against the database and must pass (Σ = 0, no floor breach, recompute equality, chain verified).
- [ ] `docs/perf-baseline.md` records the machine spec, stack config, and per-scenario TPS, p50/p95/p99 (sync and queued end-to-end) and error rate, with k6 summaries committed. It notes that target SLOs (3K/6K TPS, sync p99 < 150 ms, queued p99 < 2 s) are proven later on K8s.
- [ ] **Phase 4 gate:** the sharded hot-account scenarios show ≥5× throughput versus unsharded, and invariants hold under load; if not, the ticket documents the bottleneck found instead of claiming the gate.
- [ ] README / run-and-test guide explain how to run the suite; CHANGELOG line.
