# Clearing-batch pattern: salary and disbursement runs

A usage pattern for paying many recipients from one source balance, such as a payroll run, a
merchant settlement, or a cashback payout. It uses only existing endpoints (`POST /transactions`,
`POST /transactions/bulk`, indicator balances). The engine has no "payroll" feature.

Runnable demo: Postman folder **20 Patterns: clearing batch & FX** (`./gradlew apiTest -PapiFolder=20`).

## Why not one transfer per recipient?

Paying 5,000 employees as 5,000 `employer → employee` transfers debits the employer 5,000 times.
Every one of those debits locks the employer balance, and while a payroll runs the employer is a hot
source: concurrent requests on it wait for the lock and can time out with `423`.

The clearing batch debits the employer **once per chunk** and does the fan-out from a balance that
exists only for this run:

```
             chunk 1 (one debit)                     bulk fan-out (one item per recipient)
employer ──────────── 300.00 ──────────▶ @clearing-<run> ──── 100.00 ──▶ employee 1
                                                         └─── 200.00 ──▶ employee 2
         ──────────── 500.00 ──────────▶ @clearing-<run> ──── 250.00 ──▶ employee 3
             chunk 2 (one debit)                         └─── 250.00 ──▶ employee 4

end of run: @clearing-<run> = 0, employer debited twice, every employee credited once
```

## The flow

1. **Pick a run id** that is unique and stable across retries, for example `2026-12`. Everything
   below is derived from it.
2. **Split the recipients into chunks.** A chunk is at most `ledger.bulk.max-items` items (default
   10,000) and `ledger.bulk.max-legs` legs. Smaller chunks (a few hundred to a few thousand) keep each
   request short and make a failed chunk cheap to retry.
3. **Debit the source once per chunk** into `@clearing-<run>`, for the chunk total:

   ```json
   POST /transactions
   {
     "reference": "payroll-2026-12-chunk-1",
     "source": "bln_employer",
     "destination": "@clearing-2026-12",
     "amount": 300.00, "currency": "USD", "precision": 100,
     "meta_data": { "payroll_run": "payroll-2026-12", "chunk": 1, "recipients": 2 }
   }
   ```

   `@clearing-2026-12` does not need to exist: an indicator used as a source or destination is
   created in the general ledger (`general_ledger_id`) with the transaction's currency and precision
   the first time it is used. Indicators are unique per currency (one `@clearing-2026-12` per currency in the ledger), so a multi-currency
   run gets one clearing balance per currency.

   The employer's funds check runs once, on the chunk total. If the employer cannot cover the chunk
   the debit is refused (`TXN_INSUFFICIENT_FUNDS`) and nobody in that chunk is paid.

4. **Fan out the chunk with one bulk request** from `@clearing-<run>` to every recipient:

   ```json
   POST /transactions/bulk
   {
     "transactions": [
       { "reference": "payroll-2026-12-chunk-1-emp-1", "source": "@clearing-2026-12",
         "destination": "bln_emp_1", "amount": 100.00, "currency": "USD", "precision": 100 },
       { "reference": "payroll-2026-12-chunk-1-emp-2", "source": "@clearing-2026-12",
         "destination": "bln_emp_2", "amount": 200.00, "currency": "USD", "precision": 100 }
     ]
   }
   ```

   Leave `atomic` off. One closed or mistyped recipient account should not hold back everybody
   else's salary, and only non-atomic items can be coalesced (see below).

5. **Close the run.** When every chunk has been fanned out, `@clearing-<run>` is back at zero:

   ```
   GET /balances/indicator/@clearing-2026-12/currency/USD   →  "balance": 0
   ```

   A non-zero balance means some recipients were not paid. Fix and retry them (below), or return the
   remainder to the source with one more transfer, for example reference `payroll-2026-12-return`.

## Failures and retries stay idempotent through references

Every movement has a reference derived from the run id, chunk number and recipient, so a retry
always sends the same reference for the same money:

| Step | Reference | Sent again with the same body | Result |
|---|---|---|---|
| Chunk debit | `payroll-<run>-chunk-<n>` | `POST /transactions` replays it (`ledger.transaction.idempotent-replay`, on by default) | `200`, header `Idempotent-Replayed: true`, the original transaction. Nothing is debited twice |
| Chunk debit, different amount | same | — | `409 TXN_IDEMPOTENCY_MISMATCH`. A chunk's total can never silently change |
| Fan-out item | `payroll-<run>-chunk-<n>-emp-<i>` | a bulk item is recorded without replay | `409 TXN_DUPLICATE_REFERENCE` at that item. Nobody is paid twice |

A bulk batch runs its items in request order and stops at the first one that fails. Without
`atomic`, the items before it stay applied. The error names the failing item, for example
`failed to queue transactions[3] (Reference: payroll-2026-12-chunk-1-emp-4, …)`, and returns the
`batch_id`. To retry:

- **Re-send from the failing item onward**, with the same references. Do not re-send the items
  before it: the first already-used reference stops the batch again with `TXN_DUPLICATE_REFERENCE`.
- If you do not know how far a batch got (a timeout, a crashed client), look each reference up with
  `GET /transactions/reference/<ref>` and re-send only the ones that are missing. Or fan out the
  retry with single `POST /transactions` calls: those replay an already-recorded item instead of
  refusing it.
- Never change a reference when you retry. The reference is what makes the retry safe.

Queued items (no `skip_queue`) are checked by the worker, not in the request. A queued fan-out item
that fails its funds check later becomes a `REJECTED` `<ref>_q` copy and the other items are
unaffected; poll `GET /transactions/reference/<ref>_q` to see the outcome.

## How it uses coalescing and the hot-pair lane

Without `skip_queue` the chunk debit and the fan-out go through the partitioned queue (spec 04 §3).
The pattern is shaped to suit it:

- **Partitioning.** A task's partition is chosen by hashing its **source** balance id. Every fan-out
  item of a run has the same source, `@clearing-<run>`, so they all land in one partition and are
  applied in order, one consumer at a time.
- **Coalescing** (`ledger.transaction.enable-coalescing`, on by default; 04 §3.5). When the worker
  picks up a fan-out item, it loads up to `batch-size − 1` queued siblings, trying the same
  (source, destination) pair first, then the **same source**. All fan-out items share the source
  `@clearing-<run>`, the currency, `atomic=false`, no split and no schedule, so they qualify. The
  worker locks the union of their balances once, applies them in order with a funds check each,
  and commits them in one database transaction. A sibling that fails is rejected alone. A chunk of
  1,000 recipients therefore costs a handful of lock acquisitions on `@clearing-<run>` instead of
  1,000. This is why the fan-out must not be `atomic`: atomic items are never coalesced.
- **Hot-pair lane** (`ledger.queue.hot-lane.enabled` / `JBLINK_QUEUE_ENABLE_HOT_LANE`, off by
  default; 04 §3.6). If a (source, destination) pair keeps failing to get its lock
  (`lock-contention-threshold`, default 3 failures within `pair-ttl`, default 5 m), the pair is
  promoted and its tasks go to the serialized `ledger:q:txn:hot` stream. In this pattern the pair
  that can get hot is `employer → @clearing-<run>` when several chunk debits are sent at once, or
  when the employer is also busy with other traffic. The lane serializes them so they stop fighting
  for the lock; the fan-out pairs are each used once per run and never get hot.

With `skip_queue: true` (what the Postman demo uses, so it can assert balances straight away) each
item is applied in the request instead. It is still one debit of the employer per chunk; only the
coalescing step is skipped.

## Checklist

- One `@clearing-<run>` per run and currency; never reuse it for another run.
- Debit the source once per chunk, for the chunk total, with reference `payroll-<run>-chunk-<n>`.
- Fan out with a non-atomic bulk from `@clearing-<run>`, one reference per recipient.
- Retry with the same references; re-send only what is missing.
- The run is done when `@clearing-<run>` is zero.

See also [FX paired legs](fx-paired-legs.md) for the other documented pattern.
