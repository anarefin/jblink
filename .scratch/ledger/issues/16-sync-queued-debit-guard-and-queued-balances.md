# 16: Sync-path queued-debit guard and queued balances

**What to build:** A client that mixes queued and `skip_queue` traffic on one source balance can trust that a queued debit, once accepted, is never starved by a later sync debit: the sync funds check always subtracts the source's queued debits (D-14). Clients can also see pending work on a balance with `GET /balances/{id}?with_queued=true`, and operators can turn on the same queued-debit check for the worker path with `enable-queued-checks`.

**Blocked by:** 14: Partition worker with lease applies the queue copy

**Status:** done

- [ ] THE SYSTEM SHALL compute `queued_debit(b)` as the sum of `precise_amount` over QUEUED rows with `source = b`, excluding rows that already have a child in APPLIED, REJECTED, VOID or INFLIGHT, and `queued_credit(b)` the same way with `destination = b`, excluding rows whose `source = b`; both use the partial QUEUED indexes and never count a parent against itself (03 §9, 02 §2.7).
- [ ] WHEN a `skip_queue=true` debit is funds-checked THE SYSTEM SHALL subtract the source's `queued_debit`, computed inside the balance lock, whatever `enable_queued_checks` says, and SHALL reject with `TXN_INSUFFICIENT_FUNDS` if what remains does not cover the amount, allowing for the overdraft rules (TE-4, D-14, 03 §6).
- [ ] WHEN a queued debit was accepted before a later `skip_queue` debit on the same source THE SYSTEM SHALL NOT reject the queued debit for insufficient funds caused by the sync debit (TE-5, CG-4).
- [ ] WHEN `ledger.transaction.enable-queued-checks=true` (globally or in `tenants.settings`) THE SYSTEM SHALL also subtract `queued_debit` in the worker funds check; WHEN it is false the worker path keeps Jblink's behaviour (03 §6, 09 §1).
- [ ] WHEN a client calls `GET /balances/{id}?with_queued=true` THE SYSTEM SHALL add the `queued_debit_balance` and `queued_credit_balance` fields (01 §3.2, computed on read and never stored) to the balance response; without the parameter the response is unchanged (05 §3, 03 §9).
- [ ] WHEN a source has `allow_overdraft=true` and `overdraft_limit=0` THE SYSTEM SHALL still pass the sync funds check without consulting queued debits (unlimited overdraft, 03 §6).
- [ ] Tests pass: the sync-versus-queued ordering concurrency test (queued debits accepted first, then concurrent sync debits on the same source; no queued debit is rejected because of a later sync debit and the final balance is ≥ 0) (10 §4, phase 2 exit criterion); a funds-and-overdraft table unit test covering the queued-debit term; and the ported Jblink scenarios `TestGetQueuedAmounts_Success`, `_NoTransactions`, `_InvalidAmount` and `TestQueuedTransactionHasChild`.
- [ ] Definition of done (10 §6) met: RLS isolation test for any new table, metrics/logs without PII, spec/OpenAPI updated if the API changed.
