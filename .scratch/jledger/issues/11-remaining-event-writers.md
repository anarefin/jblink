# 11: Remaining event writers

**What to build:** Every event a Blnk webhook used to carry now lands in `ledger_events` in the commit transaction: bulk, inflight, queued batch, queued rejection and balance-monitor events. A product sees the full event history in the feed. Internal outbox work (ENQUEUE, MONITOR_EVAL, INFLIGHT_TIMER) keeps using the outbox (source: Q13, Phase 3 item 2).

**Blocked by:** 10: `ledger_events` log, transaction events, pull feed and Events page

**Status:** ready-for-agent

- [ ] The event seams left by ticket 03 in the bulk, inflight, queued-batch, queued-rejection and monitor paths now write `ledger_events` rows in the same DB transaction, with the Blnk event names (e.g. `transaction.inflight`, `transaction.void`, `transaction.rejected`, `bulk_transaction.applied`, `balance.monitor`; the exact list is documented).
- [ ] Each payload is the aggregate snapshot at commit.
- [ ] The outbox type enum contains only internal work types, and an ArchUnit or unit test guards against re-adding push types.
- [ ] The events reference doc lists every type with an example payload, and the Postman Events folder covers at least one inflight, one rejection and one monitor event.
- [ ] Tests: one IT per event type proving the event appears exactly once with the right type and payload, and that a rolled-back path leaves none.
- [ ] `./gradlew build`, Newman + coverage and docs drift build green.
