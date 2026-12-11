# Events: the `ledger_events` log and the pull feed

Jblink does not send webhooks. Every change it makes is recorded as an immutable **event** in the tenant's event log, and your product reads that log by polling `GET /events` with a cursor (jledger ticket 10, decision D-110.1).

## Guarantees

- **Written with the change.** An event is written in the same database transaction as the change it reports. It exists if and only if the change was committed; a failed or rolled-back posting leaves no event.
- **Ordered and gap-free.** Each event has a `seq`: 1, 2, 3, … per tenant, with no gaps and no duplicates. Within a tenant, `seq` order is commit order, so a reader never sees `seq` 7 before `seq` 6 is visible.
- **Immutable.** Events are never updated or deleted (a database trigger refuses it for every role), and are kept for at least seven years in monthly partitions.
- **Snapshot payloads.** `payload` is taken at commit time. For a transaction event, `payload.data` is the transaction exactly as it was saved; a later metadata update does not change it (that update is its own `transaction.metadata.updated` event).
- **Tenant-isolated.** Row-level security limits each tenant to its own events.

## Reading the feed

```
GET /events?after=<seq>&limit=<1-100>&type=<event type>
X-Jblink-Key: <master key, or an API key with events:read>
```

| Parameter | Default | Meaning |
|---|---|---|
| `after` | `0` | Your cursor: return events with a greater `seq`. |
| `limit` | `20` | Events per page, 1 to 100. Anything else is 400 `GEN_VALIDATION_ERROR`. |
| `type` | all | Only events of this type, for example `transaction.applied`. |

```json
{
  "events": [
    {
      "seq": 42,
      "event_id": "6f1c2a8e-4b7d-4f0e-9a51-2c3d4e5f6a7b",
      "type": "transaction.applied",
      "aggregate_type": "transaction",
      "aggregate_id": "txn_01a26a3c-…",
      "payload": {
        "event": "transaction.applied",
        "transaction_id": "txn_01a26a3c-…",
        "data": { "transaction_id": "txn_01a26a3c-…", "status": "APPLIED", "precise_amount": 1250, "precision": 100, "currency": "USD", "…": "…" }
      },
      "occurred_at": "2026-12-11T06:45:26.412907Z"
    }
  ],
  "next_cursor": 42
}
```

`next_cursor` is the last `seq` returned, or your `after` when the page is empty.

## Consumer loop

1. Load your stored cursor (0 the first time).
2. `GET /events?after=<cursor>&limit=100`.
3. Process the events in order. Deduplicate on `event_id` if a crash can make you process a page twice.
4. Store `next_cursor` as your cursor, in the same transaction as your own side effects where you can.
5. If the page was full, go to 2 at once; if it was empty or short, wait (for example 1 s) and go to 2.

Because `seq` has no gaps, a consumer that always resumes from its stored cursor never misses an event.

## Event types written today

| Type | Aggregate | When |
|---|---|---|
| `transaction.applied`, `transaction.inflight`, `transaction.queued`, `transaction.scheduled`, `transaction.void`, `transaction.rejected` | `transaction` | A transaction row is written with that status (sync or by the queue worker) |
| `ledger.created` | `ledger` | A ledger is created |
| `balance.created` | `balance_event` | A balance is created, including an indicator balance created on the fly |
| `<entity>.metadata.updated` | the entity's | `POST /{id}/metadata` changed it |
| `bulk_transaction.<status>`, `balance.monitor` | `bulk`, `balance_monitor` | A bulk batch finishes; a balance monitor fires |
| `ledger.self_recon.completed`, `ledger.self_recon.drift` | `self_recon` (aggregate id = `run_id`) | A self-reconciliation run (daily job or `POST /admin/self-recon/run`, D-112.1) found every balance matching its transactions, or found drift |

Self-reconciliation payloads carry `run_id`, `trigger` (`scheduled` or `manual`), `scheduled_for`
(scheduled runs only), `started_at`, `finished_at`, `balances_checked` and `drifting_balances`. A
drift event adds `drifts` (at most 100 balances; `drifts_truncated` says whether more drifted), each
`{balance_id, fields: {<column>: {stored, recomputed}}}` with amounts in minor units as strings. A
scheduled fire is recorded at most once per tenant (dedup key on the fire time):

```json
{"event": "ledger.self_recon.drift", "run_id": "sr_sched_1765391400", "trigger": "scheduled",
 "scheduled_for": "2026-12-10T18:30:00Z", "started_at": "2026-12-10T18:30:04.210Z",
 "finished_at": "2026-12-10T18:30:04.260Z", "balances_checked": 42, "drifting_balances": 1,
 "drifts": [{"balance_id": "bln_…", "fields": {"credit_balance": {"stored": "11700",
 "recomputed": "11000"}, "balance": {"stored": "3200", "recomputed": "2500"}}}],
 "drifts_truncated": false}
```

Ticket 11 completes the snapshot payloads of the bulk, inflight, queued-batch, rejection and monitor events and documents each with an example.

## Operations

- Partitions: `ledger.ensure_ledger_events_partitions(months_ahead)` creates the monthly partitions. The migration runs it for 12 months; the application runs it at start-up and daily (`ledger.events.partition-months-ahead`, default 3; `ledger.events.partition-cron`, default `0 20 0 * * *` UTC). A row whose month has no partition lands in `ledger_events_default`, so a write never fails.
- Each commit that writes events locks its tenant's `ledger_event_counters` row from just before commit until commit. Writes of one tenant's events are therefore serialized at commit; writes of different tenants are not.
