# Data retention policy

Jblink is a ledger. Its records are the audit trail that Bangladesh Bank expects a regulated
institution to keep (jledger Q8). This page states what Jblink keeps, for how long, and how the
database holds it. It applies to every deployment. Operators can make retention longer, but never
shorter.

## What is kept, and for how long

| Record | Table | Kept for | Changes allowed |
|---|---|---|---|
| Transactions (every status: applied, inflight, queued, void, rejected, ...) | `ledger.transactions` | **at least 7 years** after `created_at` | Only `meta_data` (which is recorded in `metadata_history`) and the hash-chain columns, once, when sealed |
| Transaction journal | `ledger.transaction_journal` | **at least 7 years** | None: append-only |
| Ledger events (`GET /events`) | `ledger.ledger_events` | **at least 7 years** after `occurred_at` | None: append-only |
| Metadata history | `ledger.metadata_history` | **at least 7 years** | None: append-only |
| EOD balance snapshots | `ledger.balance_snapshots` | **at least 7 years** after `snapshot_time` | None: append-only (jledger 17) |
| EOD integrity results | `ledger.eod_runs` | **at least 7 years** | None: append-only |
| Balances | `ledger.balances` | for the life of the ledger | Committed totals only grow; a balance is never deleted |

Seven years is the floor. Nothing in Jblink deletes any of these rows: there is no purge job, no
TTL and no delete API.

## No deletes

The database refuses deletes, not just the application:

- `UPDATE`/`DELETE`/`TRUNCATE` triggers on every table above raise `... is append-only` (or `cannot
  be deleted`) for every role, including the table owner (migrations V106.1, V106.2, V110.1,
  V117.1).
- The runtime role `ledger_app` has no `DELETE` or `TRUNCATE` grant on them.
- A correction is a new row: a linked reversal (`POST /transactions/{id}/reverse`), never an edit.
- The hash chain (`GET /admin/verify-chain`, and every EOD run) shows any row changed or removed
  behind the database's back.

Personal data is the products' job. Do not put PII in `meta_data`: it can never be erased from the
ledger (Q8).

## Monthly partitions

Rows are kept in **monthly partitions** so that seven years of history stays fast to query and
cheap to move to slower storage, without ever deleting a row.

- `ledger.ledger_events` is partitioned by month on `occurred_at` today (V110.1). The function
  `ledger.ensure_ledger_events_partitions(n)` creates the current month and the next `n` months. It
  runs at start-up and every day (`ledger.events.partition-cron`, `partition-months-ahead`, default
  3). A default partition catches any row whose month has no partition yet, so a write never fails.
- `transactions`, `transaction_journal`, `metadata_history` and `balance_snapshots` follow the same
  rule (one partition per month of their time column) once their volume needs it. Moving a table to
  partitions is a migration (create the partitioned table, attach the existing rows as the first
  partitions, swap the names); it copies rows and never drops one.

How partitions are kept:

1. **Never dropped or truncated.** `DROP TABLE` / `DETACH PARTITION ... ` followed by a drop is
   forbidden for any partition younger than seven years. An older partition may only be detached
   after it has been archived (step 3) and a compliance officer has approved it in writing.
2. **Created ahead.** At least three months of future partitions always exist. Monitor that the
   default partition stays empty; rows in it mean a month was missed.
3. **Archived, not deleted.** A month older than the online window may be detached and moved to
   cheaper storage (a separate tablespace, or exported and kept read-only). The CSV export
   (`POST /admin/exports`, D-117.2) writes transactions and balance snapshots to MinIO/S3 for this;
   store those objects with object lock or versioning, and keep them for the same seven years.
4. **Backed up.** Point-in-time PostgreSQL backups cover every partition. Restore tests include an
   old month.

## End of day and its evidence

The ledger's business day closes at midnight in `JBLINK_TIMEZONE` (default `UTC`; one setting for the whole ledger, ADR 0005). The EOD run takes
immutable snapshots of every balance, then checks that the balances of each currency sum to zero
and that the hash chain verifies. The result is kept in `eod_runs` and sent as the event
`ledger.eod.completed` or `ledger.eod.integrity_failed`. With `ledger.export.after-eod` on, a
passed day is also exported to MinIO/S3. See D-117.1 and D-117.2 in
[migration-blnk-to-jblink.md](migration-blnk-to-jblink.md).
