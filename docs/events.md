# Events: the `ledger_events` log and the pull feed

Jblink does not send webhooks. Every change it makes is recorded as an immutable **event** in the ledger's event log, and your product reads that log by polling `GET /events` with a cursor (jledger ticket 10, decision D-110.1).

## Guarantees

- **Written with the change.** An event is written in the same database transaction as the change it reports. It exists if and only if the change was committed; a failed or rolled-back posting leaves no event.
- **Ordered and gap-free.** Each event has a `seq`: 1, 2, 3, … one sequence for the whole ledger, with no gaps and no duplicates. `seq` order is commit order, so a reader never sees `seq` 7 before `seq` 6 is visible.
- **Immutable.** Events are never updated or deleted (a database trigger refuses it for every role), and are kept for at least seven years in monthly partitions.
- **Snapshot payloads.** `payload` is taken at commit time, and `payload.data` is the aggregate exactly as it was saved: the transaction, ledger, balance, bulk batch or monitor (jledger ticket 11). A later metadata update does not change it (that update is its own `<entity>.metadata.updated` event).

## Reading the feed

```
GET /events?after=<seq>&limit=<1-100>&type=<event type>
```

The caller needs the `reader` role (or `admin`). Callers are identified by mTLS, not by a header: each service presents its own client certificate, and the certificate's SPIFFE ID (a name such as `spiffe://jblink.local/gateway`) is mapped to roles (ADR 0005). On a laptop, call it through the Envoy proxy on port 8443 with a dev certificate made by `scripts/dev-certs.sh` (the file names may differ in your checkout):

```bash
curl --cert dev-certs/gateway.pem --key dev-certs/gateway-key.pem --cacert dev-certs/ca.pem \
  'https://localhost:8443/events?after=0&limit=100'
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

## Event types

| Type | Aggregate | When |
|---|---|---|
| `transaction.applied`, `transaction.inflight`, `transaction.queued`, `transaction.scheduled`, `transaction.void`, `transaction.rejected` | `transaction` | A transaction row is written with that status (sync or by the queue worker) |
| `ledger.created` | `ledger` | A ledger is created |
| `balance.created` | `balance_event` | A balance is created, including an indicator balance created on the fly |
| `<entity>.metadata.updated` | the entity's | `POST /{id}/metadata` changed it |
| `bulk_transaction.<status>`, `balance.monitor` | `bulk`, `balance_monitor` | A bulk batch finishes; a balance monitor fires |
| `ledger.eod.completed`, `ledger.eod.integrity_failed` | `eod_run` (id = business date) | The ledger's end-of-day run for a business date (in `JBLINK_TIMEZONE`) passed or failed its integrity check (jledger 17). Payload: `business_date`, `timezone`, `snapshot_time`, `snapshots`, `passed`, `details` (`currencies` with each `sum`, `unbalanced_currencies`, `chain` verification report) |
Every event a Blnk webhook used to carry is in the log, under Blnk's name (jledger ticket 11, D-111.1). The full list:

| Type | `aggregate_type` / `aggregate_id` | Written when (in that change's database transaction) | `payload.data` |
|---|---|---|---|
| `transaction.queued`, `transaction.scheduled` | `transaction` / the transaction | A transaction is accepted for the queue (or for later) | the transaction as saved |
| `transaction.applied`, `transaction.inflight` | `transaction` / the transaction, or the parent for a queue copy or inflight child | A posting is applied or held: sync, by the queue worker, in a coalesced batch, or as an inflight **commit** (an APPLIED child of the hold) | the transaction (or copy / child) as saved |
| `transaction.void` | `transaction` / the hold | An inflight hold is voided (by request, bulk void or the auto-void timer): a VOID child of the hold | the VOID child as saved |
| `transaction.rejected` | `transaction` / the REJECTED copy | The queue worker rejects a queued transaction, alone or as a sibling in a coalesced batch: a REJECTED `<ref>_q` copy | the REJECTED copy as saved, with `meta_data.jblink_rejection_reason` |
| `ledger.created` | `ledger` / the ledger | A ledger is created | the ledger as created |
| `balance.created` | `balance_event` / the balance | A balance is created | the balance as created |
| `transaction.metadata.updated`, `balance.metadata.updated`, `ledger.metadata.updated` | the entity's / the entity | `POST /{id}/metadata` changed it | none: `payload.meta_data` is the merged metadata as stored |
| `bulk_transaction.applied`, `bulk_transaction.inflight`, `bulk_transaction.failed` | `bulk` / the batch id | A `run_async` bulk batch finishes, or an atomic batch whose queued items have all landed or one of them was rejected. A synchronous batch answers in its response and writes no bulk event (as in Blnk) | the batch outcome and its items counted per status |
| `balance.monitor` | `balance_monitor` / the monitor | A balance monitor fires, in the evaluation's transaction (after the balance write; evaluation runs through the outbox relay) | the monitor (never its `call_back_url`) and the balance snapshot that fired it |
| `ledger.self_recon.completed`, `ledger.self_recon.drift` | `self_recon` / the run (`run_id`) | A self-reconciliation run (daily job or `POST /admin/self-recon/run`, jledger 12, D-112.1) found every balance matching its transactions, or found drift | none: the payload carries the counts and, for drift, the drifting balances (below) |

**Internal rebalance transfers (D-115.3).** The shard rebalancer of a hot balance (jledger 15) records each levelling as an APPLIED transfer from the balance to itself, reference `internal.rebalance.<txn id>`, and it emits `transaction.applied` like any posting. It moves no money (the balance's aggregate is unchanged), so a consumer that mirrors client activity should filter out `transaction.*` events whose `payload.data.reference` starts with `internal.rebalance.`.

Every payload is taken at commit and never changes afterwards. Amounts are exact: `precise_amount` and the balance fields are integers in minor units, `amount` a decimal. An unset date is left out. Each type is recorded once per change: a replayed write of the same event (same dedup key) is not recorded twice.

Self-reconciliation payloads carry `run_id`, `trigger` (`scheduled` or `manual`), `scheduled_for`
(scheduled runs only), `started_at`, `finished_at`, `balances_checked` and `drifting_balances`. A
drift event adds `drifts` (at most 100 balances; `drifts_truncated` says whether more drifted), each
`{balance_id, fields: {<column>: {stored, recomputed}}}` with amounts in minor units as strings. A
scheduled fire is recorded at most once (dedup key on the fire time):

```json
{"event": "ledger.self_recon.drift", "run_id": "sr_sched_1765391400", "trigger": "scheduled",
 "scheduled_for": "2026-12-10T18:30:00Z", "started_at": "2026-12-10T18:30:04.210Z",
 "finished_at": "2026-12-10T18:30:04.260Z", "balances_checked": 42, "drifting_balances": 1,
 "drifts": [{"balance_id": "bln_…", "fields": {"credit_balance": {"stored": "11700",
 "recomputed": "11000"}, "balance": {"stored": "3200", "recomputed": "2500"}}}],
 "drifts_truncated": false}
```

The outbox is not an event feed: it carries only internal work (`ENQUEUE`, `MONITOR_EVAL`, `INFLIGHT_TIMER`), and a unit test (`OutboxEventTypeTest`) refuses a push type such as `WEBHOOK`.

### Example payloads

Each block is the `payload` of one event (the `events[]` entry around it is shown in [Reading the feed](#reading-the-feed)).

`transaction.applied` of an inflight commit (aggregate: the hold):

```json
{
  "event": "transaction.applied",
  "transaction_id": "txn_01a263e9-4882-71dd-b3c2-a4605561b10b",
  "parent_transaction_id": "txn_01a263e9-47f0-7a1c-9e61-0c2b5d1e8a44",
  "data": {
    "transaction_id": "txn_01a263e9-4882-71dd-b3c2-a4605561b10b",
    "parent_transaction": "txn_01a263e9-47f0-7a1c-9e61-0c2b5d1e8a44",
    "amount": 30, "precise_amount": 3000, "precision": 100, "currency": "USD",
    "source": "bln_…src", "destination": "bln_…dst",
    "reference": "ref_01a263e9-…", "description": "card auth",
    "status": "APPLIED", "hash": "9c1f…",
    "allow_overdraft": true, "overdraft_limit": null, "inflight": false, "atomic": false,
    "created_at": "2026-12-11T07:04:39.983308Z",
    "meta_data": { "allow_overdraft": true }
  }
}
```

`transaction.void` (aggregate: the hold): the same shape, with `"event": "transaction.void"`, `data.status` `"VOID"` and `data.precise_amount` the released remainder.

`transaction.inflight`, `transaction.queued`, `transaction.scheduled`: the same shape; `parent_transaction_id` and `data.parent_transaction` appear only when the row has a parent (a queue copy, an inflight child, a split leg or bulk item).

`transaction.rejected` (aggregate: the REJECTED copy):

```json
{
  "event": "transaction.rejected",
  "transaction_id": "txn_8581d897-a4c5-4f26-aeea-d2f7dc22becf",
  "parent_transaction_id": "txn_01a263e9-4ac2-7aa3-846a-8890219b27e8",
  "data": {
    "transaction_id": "txn_8581d897-a4c5-4f26-aeea-d2f7dc22becf",
    "parent_transaction": "txn_01a263e9-4ac2-7aa3-846a-8890219b27e8",
    "amount": 75, "precise_amount": 7500, "precision": 100, "currency": "USD",
    "source": "bln_…", "destination": "bln_…",
    "reference": "order-42_q", "description": "",
    "status": "REJECTED", "hash": "…",
    "allow_overdraft": false, "overdraft_limit": null, "inflight": false, "atomic": false,
    "created_at": "2026-12-11T07:04:40.120001Z",
    "meta_data": { "QUEUED_PARENT_TRANSACTION": "txn_01a263e9-4ac2-…", "jblink_rejection_reason": "insufficient funds in source balance" }
  }
}
```

`ledger.created`:

```json
{
  "event": "ledger.created",
  "ledger_id": "ldg_01a263eb-132a-7b10-b6c6-4d2f16857145",
  "data": {
    "ledger_id": "ldg_01a263eb-132a-7b10-b6c6-4d2f16857145",
    "name": "cards",
    "created_at": "2026-12-11T07:04:39.950112Z",
    "meta_data": { "team": "ops" }
  }
}
```

`balance.created` (`indicator` and `precision` are left out when unset):

```json
{
  "event": "balance.created",
  "balance_id": "bln_01a263eb-1332-7767-8c5c-d94b79fb532d",
  "data": {
    "balance_id": "bln_01a263eb-1332-7767-8c5c-d94b79fb532d",
    "ledger_id": "ldg_01a263eb-132a-7b10-b6c6-4d2f16857145",
    "currency": "USD", "precision": 100,
    "balance": 0, "credit_balance": 0, "debit_balance": 0,
    "inflight_balance": 0, "inflight_credit_balance": 0, "inflight_debit_balance": 0,
    "version": 1,
    "created_at": "2026-12-11T07:04:39.983308Z",
    "meta_data": {}
  }
}
```

`transaction.metadata.updated` (likewise `balance.` and `ledger.`); `event_id` is unique per update:

```json
{
  "event": "transaction.metadata.updated",
  "entity": "transaction",
  "entity_id": "txn_01a263e9-…",
  "event_id": "evt_01a263ec-…",
  "timestamp": "2026-12-11T07:05:01.004Z",
  "meta_data": { "tier": "gold", "allow_overdraft": true }
}
```

`bulk_transaction.applied` (`bulk_transaction.inflight` is the same; `transactions` counts the batch's items by status, a queued item by its queue copy's status once the worker wrote one):

```json
{
  "event": "bulk_transaction.applied",
  "batch_id": "bulk_01a263ed-…",
  "status": "applied",
  "timestamp": "2026-12-11T07:05:12.331Z",
  "transaction_count": 2,
  "data": { "batch_id": "bulk_01a263ed-…", "status": "applied", "transaction_count": 2, "transactions": { "APPLIED": 2 } }
}
```

`bulk_transaction.failed` carries `error` (what happened to the rest of the batch) instead of `transaction_count` at the top level, and `transaction_count` 0 in `data`:

```json
{
  "event": "bulk_transaction.failed",
  "batch_id": "bulk_01a263ee-…",
  "status": "failed",
  "timestamp": "2026-12-11T07:05:20.010Z",
  "error": "… the 1 applied transactions have been refunded",
  "data": { "batch_id": "bulk_01a263ee-…", "status": "failed", "transaction_count": 0, "error": "…", "transactions": { "APPLIED": 1, "QUEUED": 1 } }
}
```

`balance.monitor` (aggregate: the monitor; `condition_state` only for an edge monitor):

```json
{
  "event": "balance.monitor",
  "monitor_id": "mon_01a263ef-…",
  "balance_id": "bln_01a263eb-…",
  "data": {
    "monitor_id": "mon_01a263ef-…",
    "balance_id": "bln_01a263eb-…",
    "description": "low",
    "created_at": "2026-12-11T07:05:30.100Z",
    "condition": { "value": 10, "precision": 100, "precise_value": 1000, "field": "balance", "operator": "<" },
    "trigger": "edge",
    "condition_state": true,
    "balance": {
      "balance_id": "bln_01a263eb-…",
      "balance": 500, "credit_balance": 500, "debit_balance": 0,
      "inflight_balance": 0, "inflight_credit_balance": 0, "inflight_debit_balance": 0,
      "version": 2
    }
  }
}
```

Postman folder 22 (Events) shows `transaction.applied`, `transaction.void`, `transaction.rejected` and `balance.monitor` end to end.

## Operations

- Partitions: `ledger.ensure_ledger_events_partitions(months_ahead)` creates the monthly partitions. The migration runs it for 12 months; the application runs it at start-up and daily (`ledger.events.partition-months-ahead`, default 3; `ledger.events.partition-cron`, default `0 20 0 * * *` UTC). A row whose month has no partition lands in `ledger_events_default`, so a write never fails.
- Each commit that writes events locks the single `ledger_event_counters` row (one row for the whole ledger) from just before commit until commit. Writes of events are therefore serialized at commit.

To receive these events on Kafka instead of polling, run the `cdc` compose profile: see [cdc.md](cdc.md) (jledger 13, D-113.1).
