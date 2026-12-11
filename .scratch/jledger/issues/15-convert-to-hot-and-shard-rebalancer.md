# 15: Convert to hot and shard rebalancer

**What to build:** An admin can turn an existing busy balance into a hot one. In the background, a rebalancer keeps shard funds level, so debits rarely hit the slow lock-all path. Every rebalance is an auditable zero-sum internal transfer that is hidden from normal listings (source: Q12, Phase 4 items 3–4).

**Blocked by:** 14: Hot balances: sharded credits and debits

**Status:** ready-for-agent

- [ ] WHEN an admin calls `POST /balances/{id}/shard` with a valid `shard_count` on a non-hot balance that has no inflight amount THE SYSTEM SHALL create the shards, move the current amounts into them (the aggregate is unchanged) and set `shard_count`.
- [ ] WHEN the balance has inflight funds, is already hot, or is not found THE SYSTEM SHALL reject the request with documented codes (409 / 409 / 404). Non-admin callers → 403.
- [ ] A leader-elected rebalancer job (following the existing leader-elected job pattern) periodically levels shard funds on hot balances through internal zero-sum transfers with reference prefix `internal.rebalance`. The interval and skew threshold are configurable.
- [ ] Rebalance transfers are excluded from user transaction listings by default, can be included with an explicit filter, and appear in the hash chain, journal and `ledger_events` (audit trail).
- [ ] A shard-skew metric is exposed per hot balance (for ticket 18's dashboards).
- [ ] OpenAPI, Postman, frontend registry and docs are updated; CHANGELOG line.
- [ ] Tests: conversion IT (amounts preserved, inflight rejection); rebalancer IT (skew reduced, Σ unchanged, invariants hold, listing filter); leader election, so only one worker rebalances.
- [ ] `./gradlew build`, Newman + coverage and docs drift build green.
