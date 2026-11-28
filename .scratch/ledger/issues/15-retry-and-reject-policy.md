# 15: Retry and reject policy for queued transactions

**What to build:** A queued transfer that cannot be applied now gets a definite outcome instead of looping: business failures such as insufficient funds or a currency mismatch are rejected at once with a REJECTED queue copy carrying the reason, while transient failures such as lock contention are retried, first inline and then on the partition's retry stream so one poison transaction cannot stall its partition (ADR 0002). Consumers learn the outcome from the REJECTED `<ref>_q` row and its `transaction.rejected` webhook event, and balances never change on a rejection.

**Blocked by:** 14: Partition worker with lease applies the queue copy

**Status:** done

- [ ] WHEN a worker fails with insufficient funds THE SYSTEM SHALL reject immediately, unless `ledger.queue.insufficient-fund-retries=true` (globally or in `tenants.settings`), in which case it retries up to `ledger.queue.max-retry-attempts` (5) and then rejects (04 §3.4, 09 §1).
- [ ] WHEN a worker fails with overdraft limit exceeded, currency mismatch (D-1), precision mismatch (D-15) or any validation error, or the amount is zero, THE SYSTEM SHALL reject without retrying (04 §3.4, 03 §4 step 11).
- [ ] WHEN a worker fails with lock contention THE SYSTEM SHALL retry with backoff, or reject immediately when `ledger.queue.reject-lock-contention-immediately=true`; an optimistic-lock conflict is always retried (04 §3.4). The hot-pair contention counter is left as a hook for ticket 19.
- [ ] WHEN a worker fails with any other error THE SYSTEM SHALL retry with exponential backoff and jitter (base 1s, max 5min) and reject at max attempts (04 §3.4).
- [ ] WHEN a retryable failure occurs THE SYSTEM SHALL retry inline at most `partition-retry-inline-max` (3) times with short backoff and then move the message to `ledger:q:txn:{p}:retry` and acknowledge it on the main stream, so later messages on the partition proceed; the retry stream is consumed by the partition's lease holder (04 §4, ADR 0002).
- [ ] WHEN a message cannot be processed at all (unparseable payload, or the rejection write itself keeps failing past max attempts) THE SYSTEM SHALL move it to `ledger:q:dlq` with the error, count it, and never drop it silently (04 §3.1).
- [ ] WHEN a transaction is rejected THE SYSTEM SHALL insert, in one DB transaction, a REJECTED queue copy `<ref>_q` with `meta_data.jblink_rejection_reason = <message>` and a `WEBHOOK transaction.rejected` outbox row (delivered once ticket 26 lands), leaving both balances unchanged (03 §14, 04 §3.4).
- [ ] Metrics `ledger.worker.retries.total{reason}` and `ledger.transaction.rejected.total{reason}` are exported, and `/actuator/queues` reports retry and DLQ counts per partition (09 §2).
- [ ] Tests pass: a poison-message test (one transaction failing with a retryable error on a partition does not block the following transactions beyond the inline retries); a rejection test asserting the REJECTED row, reason and unchanged balances; the funds-race test where two queued debits compete and the loser is REJECTED with no double spend (ADR 0002, CG-1); and the ported Jblink scenarios `TestProcessTransaction_InsufficientFundsRejects`, `TestHasReachedMaxRetryAttempt`, `TestShouldRejectLockContentionImmediately` and the rejection half of `TestRejectTransaction_QueuesPostTransactionHook`.
- [ ] Definition of done (10 §6) met: RLS isolation test for any new table, metrics/logs without PII, spec/OpenAPI updated if the API changed.
