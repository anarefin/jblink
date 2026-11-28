# 32: Hash chain and `verify-chain` runner

**What to build:** When an operator enables `ledger.transaction.hashchain.enabled`, a background job seals every transaction row into a per-tenant, tamper-evident SHA-256 hash chain shortly after it is written. An operator can then run `verify-chain` (as a CLI command or an admin endpoint) to replay a tenant's chain from genesis and get either a clean result or the first row where the stored hash diverges. Chain backlog, head and lag are visible as metrics.

**Blocked by:** 14: Partition worker with lease applies the queue copy

**Status:** ready-for-agent

- [ ] WHILE `ledger.transaction.hashchain.enabled=true` THE SYSTEM SHALL run a leader-elected sealing job every `ledger.transaction.hashchain.poll-interval` (default 5s) that seals only rows older than `trailing-delay` (default 30s), in batches of up to `batch-size` (default 1000), at most 50 batches per tick, per tenant; WHILE it is false, no sealing job runs and rows keep null chain columns (03 §13, 09 §1.1).
- [ ] WHEN sealing a tenant's batch THE SYSTEM SHALL lock that tenant's chain state row (`FOR UPDATE`) and process unsealed rows in apply-sequence (`id`) order, setting `chain_seq = last_seq + 1`, `chain_prev_hash = head_hash`, and advancing the chain state's `last_seq`, `head_hash` and `updated_at` in the same DB transaction (03 §13, 02 §2.10).
- [ ] `chain_hash` SHALL be `sha256_hex(prev|transaction_id|source|destination|amount|precise_amount|currency|status|reference|created_at)` with `created_at` in RFC 3339 nano, UTC; a unit test SHALL pin the exact byte format against Blnk's `model/chain.go` vectors (03 §13).
- [ ] Each tenant SHALL have its own chain starting from the all-zero genesis hash; WHEN a tenant is created THE SYSTEM SHALL seed its chain state row, and WHEN a tenant has no chain state row (created before this ticket) THE SYSTEM SHALL create it before sealing (02 §2.10, 02 §4).
- [ ] Sealing SHALL only write the chain columns, which the transaction immutability trigger allows; an attempt to change any other column of a sealed row SHALL still be rejected (02 §2.7).
- [ ] WHEN an operator runs `--ledger.command=verify-chain [--tenant=<id>]` THE SYSTEM SHALL replay each selected tenant's chain from genesis, recompute every hash, and exit 0 with a clean report, or exit non-zero reporting the tenant, `chain_seq` and `transaction_id` of the first divergence (03 §13, 09 §5).
- [ ] THE SYSTEM SHALL expose the same verification as a platform-admin-only endpoint returning the same report; tenant keys SHALL be refused (03 §13, 07 §1).
- [ ] THE SYSTEM SHALL publish gauges `ledger.chain.backlog`, `ledger.chain.head_seq` and `ledger.chain.lag_seconds` with a tenant tag gated by `ledger.metrics.tenant-tag-enabled` (03 §13, 09 §2).
- [ ] Tests: two sealer instances never assign the same `chain_seq` or fork a tenant's chain; queued rows applied by the worker are sealed in apply order; a row tampered with through the admin DB role makes `verify-chain` report exactly that row; verification passes after sealing 1M rows (10 §5 phase 6 exit, run as a tagged slow test); port Blnk's `chain_worker` test scenarios.
- [ ] Definition of done (10 §6) met: RLS isolation test for any new table, metrics/logs without PII, spec/OpenAPI updated if the API changed.
