# 08: Invariant property tests and chaos tests

**What to build:** A test suite proves the ledger's core invariants under random concurrent load and under infrastructure failure. A failure in Redis, locks or workers can cost availability but never correctness. This closes Phase 2 (source: Q16, Phase 2 items 4–5 and gate).

**Blocked by:** 06: Append-only money rows, linked reversals and metadata history; 07: Postgres as final guard and scheduled chain verification

**Status:** ready-for-agent

- [ ] A reusable invariant checker (in the test-support module) asserts, for a tenant: Σ balances per (tenant, currency) = 0; no balance below its floor/overdraft limit; each stored balance equals a recomputation from its transactions; the hash chain verifies.
- [ ] jqwik property tests against Testcontainers Postgres + Redis generate random concurrent sequences of sync, queued, inflight commit/void, bulk and reversal operations and assert the invariants after each run. They reuse the existing balance-amount test patterns and the shared ledger containers.
- [ ] A property test shows that replaying any accepted message N times (same reference / same stream entry) gives the same final state as replaying it once.
- [ ] Chaos tests extend the existing Toxiproxy Redis-outage and restart ITs: Redis killed mid-post; Redis partitioned mid-post; a lock lease expiring while a post is in flight; a worker restarted mid-batch; a stream entry delivered twice. Each asserts the invariant checker passes once the system has recovered.
- [ ] The suites run in a named CI Gradle profile/task and are documented in the run-and-test guide. Run time is kept reasonable (e.g. ≤10 min locally).
- [ ] **Phase 2 gate:** property and chaos suites green in the CI profile; `./gradlew build` coverage gate (85%) holds.
