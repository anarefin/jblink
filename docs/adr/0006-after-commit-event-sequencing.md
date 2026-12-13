# Event seqs are given after commit

Status: accepted, 2026-12-12. Changes how D-110.1 is implemented; the feed contract (`GET /events?after=<seq>`, one gap-free `seq` for the ledger) is unchanged.

## Context

Every change in the ledger writes its events in its own database transaction (D-110.1). Until now each event also took its `seq` in that transaction, from the single row of `ledger.ledger_event_counters`. That row lock was held from just before the commit until the commit had been flushed to the WAL, so every commit in the ledger waited for the one before it.

The 2026-12-12 load suite (`load-tests/results/2026-12-12-fresh/`) showed this lock was the ledger's limit:

- 75–86 % of active Postgres backends waited on `Lock/transactionid` for the counter row.
- p2p reached about 416 TPS against 3,000 offered, with Postgres CPU far from its 2.5-core cap.
- The multi-tenant build had one counter row per tenant. With 8 tenants it reached 698 TPS average and 1,433 peak, until Postgres CPU ran out (`docs/perf-baseline.md`).

We were also asked to shard Postgres. A global lock taken by every commit cannot be split across database nodes, and keeping it would serialise a sharded ledger as well. It has to leave the commit path first.

## Decision

1. **A change writes its events without a seq** to `ledger.ledger_event_inbox` (V122.1), in its own transaction, without any shared lock. The dedup key is unique in the inbox, and a key that already has a seq is not written again.
2. **The event sequencer gives the seqs after commit** (`LedgerEventSequencer`). In one transaction per batch it:
   - locks the counter row;
   - takes up to `batch-size` committed inbox rows in commit order;
   - drops rows whose key already has a seq;
   - gives the rest the next seqs, without gaps;
   - inserts them into `ledger_events` and `ledger_event_keys`;
   - deletes the batch from the inbox;
   - stores the last seq.

   Only the sequencer locks the counter row, never a posting.
3. **Commit order** comes from Postgres commit timestamps (`track_commit_timestamp=on`), with ties broken by xid and then by inbox id. Why this is correct:
   - When one transaction waited for another, the other one is visible before the waiting one can commit. Postgres takes a transaction out of the running set before it releases its locks.
   - So any batch that holds the later change holds, or follows, the earlier one, and its commit timestamp is earlier.
   - A transaction that is still open is never skipped over. It gets the next seq after it commits.
   - Without commit timestamps the sequencer falls back to xid order and logs a warning. Seqs stay gap-free, but two dependent changes may then be ordered by when they started.
4. **When it runs:**
   - As a leader-elected job on worker instances (`ledger:lock:job:event-sequencer`, every `ledger.events.sequencer.interval`, default 50 ms).
   - Before every `GET /events` (`catch-up-on-read`, default on). A reader therefore sees every event committed before its request, as before.
5. **Metrics:** timer `ledger.events.sequencer.lag` (commit to seq) and gauge `ledger.events.inbox.depth`. Both are on the "Event sequencer" panel of the ledger health dashboard.

## Consequences

- Postings no longer wait for each other on the event counter. The next limits are Postgres CPU and the WAL flush, which is what Postgres sharding would spread.
- `GET /events` is unchanged for consumers: one gap-free `seq`, events in commit order, a rolled-back change leaves no event.
- A read of the feed may write: it runs the sequencer first. Many readers polling at once take turns on the counter row, but postings never do.
- **CDC:** `ledger_events` rows now reach the publication from the sequencer's transactions, in seq order. That is the same table and payload as before, so Debezium consumers see no change except a few milliseconds of extra delay.
- **New requirement:** Postgres must run with `track_commit_timestamp=on`. Compose, the load-test overlay and Testcontainers set it. A production database needs it in `postgresql.conf`, and turning it on needs a restart.
- Events in a direct SQL read of `ledger_events` appear up to one interval after the commit. Tests that read the table directly call `LedgerEventSequencer.drain()` first.
- The load-test invariant check waits for the inbox to empty, then checks that seqs are exactly `1..max` and that each event has its key row.

## Considered Options

- **Striped counters** (N counter rows, an event id of `(stripe, seq)`): this divides the contention by N, but the lock stays on the commit path, and the feed would need one cursor per stripe. That breaks every consumer. Rejected for now. It remains the natural model for per-shard counters if the ledger is sharded and a global feed is no longer wanted.
- **A Postgres `SEQUENCE` with gaps allowed**: no lock and the least code, but rolled-back changes would leave gaps, which breaks the gap-free promise of D-110.1. Rejected.
- **Kafka (CDC) as the feed**, with offsets as the cursor: exact commit order from the WAL, but Kafka would become mandatory (today it is the opt-in `cdc` profile) and `/events` would change. Rejected.
- **Only batching more postings per commit**, or tuning the WAL (`commit_delay`): this helps the queued path or shortens the lock, but synchronous postings would still go one at a time. Rejected as the fix; WAL tuning stays a later option.

## Postgres sharding: deferred

These options were compared for sharding the ledger's Postgres. The decision is deferred until the load suite has been re-run without the counter lock, so it can be made on measured limits:

- **Oracle Globally Distributed Database:** a full port of the schema, the PL/pgSQL triggers and the native SQL, plus Oracle licences. Not pursued.
- **Citus:** cross-shard transfers commit atomically with built-in two-phase commit, and the app keeps one DataSource. Costs:
  - primary and unique keys must include the distribution column, so `UNIQUE(reference)` and the `transactions → balances` foreign keys must be reworked;
  - triggers on distributed tables are limited;
  - support for Postgres 18 must be checked.
- **Plain Postgres with routing in the application:** fixed logical shards keyed by `balance_id`, and a routing DataSource. Most control and no new dependency, but transfers that span two shards need a clearing-account saga or app-coordinated two-phase commit, and global jobs must fan out.
