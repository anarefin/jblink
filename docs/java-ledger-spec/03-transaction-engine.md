# 03: Transaction Engine

## 1. Overview
A transaction request moves `precise_amount` from a **source** balance to a **destination** balance. Rows are append-only (TXN-1). A logical transfer may produce several rows:

| Row | Reference | parent_transaction | Status |
|---|---|---|---|
| Original (queued path) | `<ref>` | (empty) or bulk ID | QUEUED or SCHEDULED |
| Queue copy, applied by a worker | `<ref>_q` | original's `transaction_id` | APPLIED, INFLIGHT or REJECTED |
| Split leg *n* (1-based) | `<ref>_<n>` | original's `transaction_id` | QUEUED, then its own `_q` copy |
| Inflight commit | caller reference, or `ref_<uuid>`, or `<leg>_commit_<actionId>` | inflight transaction | APPLIED |
| Inflight void | as above, with `void` | inflight transaction | VOID |
| Refund | `<original_txn_id>_refund` | original | (normal lifecycle) |
| Lineage shadow | `<ref>_shadow_<provider>`, `<ref>_release_<provider>`, `<ref>_receive_<provider>` | — | APPLIED or INFLIGHT |

Sources: `transaction_queue.go:415-460`, `transaction_inflight.go:641-645`, `transaction_refunds.go:200-240`, `lineage_credit.go:154`, `lineage_debit.go:117-121`.

> **Reporting rule:** balance replays, statements and reconciliation MUST count only `status='APPLIED'` rows (plus INFLIGHT rows for inflight views). QUEUED parents are intent records and MUST NOT be summed.

## 2. Status state machine
```
                    ┌────────────── scheduled_for set ─────────────┐
 request ──► QUEUED ┤                                               ├─► worker ──► APPLIED
                    └────────► SCHEDULED ──(time reached)───────────┘        ├──► INFLIGHT ──commit──► (child) APPLIED
                                                                             │            └──void────► (child) VOID
                                                                             └──► REJECTED
 skip_queue=true ──────────────────────────────────────────────────────► APPLIED | INFLIGHT (single row)
```
- `COMMIT` is an action, never a stored status. It is stored as `APPLIED` (`transaction_execution.go:199`).
- Worker status mapping: QUEUED, SCHEDULED, APPLIED and COMMIT become **APPLIED**. VOID stays **VOID**. Any of these becomes **INFLIGHT** when the inflight flag is set.

Java: `enum TransactionStatus { QUEUED, SCHEDULED, APPLIED, INFLIGHT, VOID, REJECTED }`, plus a separate `enum InflightAction { COMMIT, VOID }`.

## 3. Recording a transaction (`POST /transactions`)
Main code: `transaction_queue.go:69-204`.

1. **Validate the request** (05 §6.1). Then resolve `amount` or `precise_amount` to `precise_amount` (01 AM-4).
2. **Prepare it:**
   - `created_at = now()` (UTC).
   - `effective_date` defaults to `created_at`.
   - `hash = sha256(amount_str+reference+currency+source+destination)`.
   - Generate a `txn_` ID.
   - Mirror the flags into `meta_data` (D-9): `inflight`, `atomic` and `allow_overdraft` are set to `true` when on and **removed** when off. `overdraft_limit` is stored only when `allow_overdraft && overdraft_limit > 0`. Any client-supplied values for these keys are overwritten.
3. **Resolve indicators.** A `@xxx` source or destination is looked up by `(tenant, indicator, currency)`. If none exists, the balance is created in the general ledger. Creation is race-safe: on a unique-violation, re-read the balance (`balance.go:189`, `transaction_execution.go:41`).
4. **If `dry_run`:** compute a preview (§10) and return **200** without persisting anything.
5. **If `skip_queue=true`:** run synchronously (§4) and return **201** with the final row (APPLIED or INFLIGHT).
6. **Otherwise (queued path):**
   - Status is `SCHEDULED` if `scheduled_for` is set, else `QUEUED`.
   - **Backpressure check** (04 §7). If it fails, return 503 `QUEUE_BACKPRESSURE`.
   - **Persist the original row first** (QUEUED), and set `meta_data.QUEUED_PARENT_TRANSACTION = transaction_id`.
   - Build the **queue copy**: a new `txn_` ID, `parent_transaction` = the original, `reference = <ref>_q`.
   - In the **same DB transaction**, insert an `outbox_events` row of type `ENQUEUE` (04 §3.2). It is published to Redisson after commit. This replaces Jblink's best-effort enqueue at `transaction_queue.go:198-202`.
   - If `scheduled_for` is set, delivery is delayed until that time.
   - Respond **201** with the original row (status QUEUED or SCHEDULED).
   - Emit the ledger event `transaction.queued` or `transaction.scheduled` (to `LedgerEventSink`, a no-op until jledger ticket 10).
7. **Splits** (§5): each leg is persisted as its own QUEUED row with reference `<ref>_<n>` and gets its own `_q` copy (`transaction_queue.go:339-360, 456-460`).
8. **Inflight timers:** `inflight_expiry_date` schedules an auto-void, and `inflight_commit_date` schedules an auto-commit (`transaction_queue.go:110-123`).

**Acceptance criteria**
- **TE-1:** WHEN a queued transaction is accepted THE SYSTEM SHALL persist the QUEUED row and the enqueue outbox row in one DB transaction before responding 201.
- **TE-2:** WHEN `reference` already exists for the tenant THE SYSTEM SHALL NOT create any row, and SHALL respond as §3.1 describes: a replay or 409 `TXN_IDEMPOTENCY_MISMATCH` when `ledger.transaction.idempotent-replay=true`, and 409 `TXN_DUPLICATE_REFERENCE` when it is `false`.
- **TE-3:** WHEN `skip_queue=true` THE SYSTEM SHALL return the applied row with status APPLIED or INFLIGHT in the response.

### 3.1 Idempotent replay **[DEVIATION D-13]**
A client that times out cannot tell whether the transaction was recorded. Jblink answers a retry with 409, which forces a lookup. This service treats `reference` as an idempotency key for `POST /transactions`.

- **Request fingerprint:** SHA-256 over a canonical serialization (fixed field order, UTF-8, timestamps in RFC 3339 UTC, absent fields as `null`) of: `precise_amount` (after AM-4 resolution), `precision`, `currency`, `source`, `destination`, `sources[]`, `destinations[]`, `inflight`, `allow_overdraft`, `overdraft_limit`, `skip_queue`, `scheduled_for`, `effective_date` (only if the client sent it), `inflight_expiry_date` and `inflight_commit_date`. `description` and `meta_data` are **excluded**, so a client that rebuilds a slightly different description still replays. Indicators are fingerprinted as sent (`@fee_gl`), not as resolved IDs.
- **Stored** in `transactions.request_fingerprint` (02 §2.7) on the row that carries the client's reference: the QUEUED or SCHEDULED parent on the queued path, the final row on the sync path. Queue copies, legs and other derived rows leave it null.
- **Flow:** before persisting anything (after validation, before step 3), look up `(tenant, reference)`.
  - Not found → continue normally.
  - Found, fingerprint matches → respond **200** with the stored row **as it is now**, transformed exactly like a normal response (05 §6.2), with header `Idempotent-Replayed: true`. The QUEUED parent is returned as it stands; the client finds the final status as described in 11 §6. Write no rows, no outbox events and no ledger events.
  - Found, fingerprint differs, or the stored fingerprint is null (a row from before the migration) → 409 `TXN_IDEMPOTENCY_MISMATCH` with `error_detail: {transaction_id, reference}`.
- **Race:** two concurrent requests with the same reference can both pass the lookup. The insert into `uq_txn_reference` decides the winner. The loser catches the unique violation (06 §2), re-reads the row and applies the match or mismatch rule above. On the sync path the loser has done no balance update yet, because the reference is validated under the lock before balances are written (§4 step 4).
- **Failed requests are not stored.** A sync request rejected by validation, the funds check or a lock timeout (423) persists no row, so a retry with the same reference **runs again**. This is the intended behaviour: the client retries until it gets a definite answer.
- **Sync splits:** a `skip_queue=true` request with `sources` or `destinations` records only its legs (`<ref>_<n>`), and no row carries the bare reference. Replay does not cover this case in v1: a retry fails on the first leg's reference with 409 `TXN_DUPLICATE_REFERENCE`, and the client looks up `GET /transactions/reference/{ref}_1`. Queued splits are covered, because the QUEUED parent carries `<ref>`. **As built (ticket 14):** a queued split stores only its QUEUED legs, as Jblink's `processSplitTransactions` does, and no parent row: a stored `<ref>` parent would be counted by `queued_debit` (§9) next to its own legs, and would never get a terminal child of its own. A queued split is therefore not replayed either; a retry is 409 `TXN_DUPLICATE_REFERENCE` on `<ref>_1`.
- **Scope:** `POST /transactions` only. `POST /transactions/bulk` keeps its `batch_id` semantics. Refunds keep `TXN_ALREADY_REFUNDED` (§8). Inflight commit and void keep IF-8.
- **Flag off** (`ledger.transaction.idempotent-replay=false`): no lookup and no fingerprint check; a duplicate reference gives 409 `TXN_DUPLICATE_REFERENCE`, exactly as in Jblink.

**Acceptance criteria**
- **TE-2a:** WHEN a `POST /transactions` request carries an existing reference AND its fingerprint matches the stored fingerprint THE SYSTEM SHALL respond 200 with the stored row and header `Idempotent-Replayed: true`, and SHALL NOT write any transaction, balance or outbox row.
- **TE-2b:** WHEN a `POST /transactions` request carries an existing reference AND its fingerprint differs from the stored one or the stored one is null THE SYSTEM SHALL respond 409 `TXN_IDEMPOTENCY_MISMATCH` with the existing `transaction_id` in `error_detail`.
- **TE-2c:** WHEN N requests with the same reference and fingerprint arrive concurrently THE SYSTEM SHALL create exactly one row and apply its balance effect once, and SHALL answer every other request as TE-2a.

## 4. Applying a transaction (worker, or `skip_queue`)
Port of `transaction_execution.go:523-682`.

1. Resolve indicators to balance IDs.
2. **Acquire the distributed multi-lock** on `{source, destination}`, sorted lexicographically (04 §2).
3. (Pre-transaction hooks were removed by jledger ticket 03, D-31.)
4. **Validate the reference:** if `(tenant, reference)` exists → `DuplicateReferenceException`. A worker treats this as already processed and acknowledges the task.
5. **Load both balances** inside the lock. If `enable_queued_checks` is on, also compute queued debits (§9).
6. **Currency check (D-1):** `txn.currency` must equal `source.currency` and `destination.currency`, otherwise `TXN_VALIDATION_ERROR` ("currency mismatch").
   **Precision check (D-15):** for each balance whose `precision` is set, `txn.precision` must equal it, otherwise `TXN_VALIDATION_ERROR` ("precision mismatch"). A balance whose `precision` is null takes `txn.precision` in the same balance update.
7. **Funds check** (§6) against the source.
8. **Apply in memory:**
   - Not inflight: `source.debit_balance += amt` and `dest.credit_balance += amt`.
   - Inflight: `source.inflight_debit_balance += amt` and `dest.inflight_credit_balance += amt`.
   - Then recompute the derived fields (`model/model.go:495`).
9. **One DB transaction (default READ COMMITTED):**
   - `UPDATE balances … SET …, version = version + 1 WHERE balance_id = ? AND version = ?` for each balance. If 0 rows are affected → `OptimisticLockException` (409 `GEN_CONFLICT`) (`database/balance.go:876-910`). `currency` is never in the SET clause.
   - `INSERT` the transaction row with its final status.
   - `INSERT` the outbox rows: `INDEX` (the transaction plus both balances), `MONITOR_EVAL` (per balance), and `LINEAGE` when either balance has `track_fund_lineage`. The `transaction.<status>` event goes to `LedgerEventSink` in the same transaction (a no-op until jledger ticket 10; ticket 03 removed the `WEBHOOK` and `HOOK` rows).
10. Release the lock.
11. **Zero amount:** a zero-amount split leg on the direct path is dropped silently and not persisted (`transaction_execution.go:503`). A zero-amount transaction that reaches the queue is REJECTED.

## 5. Split (multi-source / multi-destination) algorithm
Port of `model/transaction.go:130-511` (`CalculateDistributionsPrecise`).

Only one side may be split. The other side MUST be a single balance. The algorithm works on `total` (precise, as a `BigDecimal` with scale 0):

1. If `total == 0`: every identifier gets 0.
2. If `0 < total ≤ 1` minor unit: the first distribution gets everything and the others get 0.
3. **Fixed amounts first.**
   - Use `precise_distribution` if set; otherwise `distribution × precision`, where `distribution` is a decimal string.
   - Negative values → `TXN_INVALID_DISTRIBUTION`.
   - Accumulate them into `fixedTotal`.
4. **Percentages** (`"NN%"`).
   - Negative values → error.
   - `raw = total × pct / 100`. If `0 < raw < 1`, set it to 0.
   - Accumulate `totalPct`.
5. **Validate:** `totalPct ≤ 100` **and** `fixedTotal ≤ total`, otherwise "total distributions exceed 100% or total amount".
6. **Adjust percentages:** `target = total × totalPct / 100`. Add `target − Σpercent` to the **largest** percentage share.
7. **Combine:** fixed and percentage amounts are truncated to integers (`BigInt()`). `amountLeft = total − Σpercent`.
   - Jblink subtracts only the percentages from `amountLeft`; the fixed amounts are not subtracted. Step 9 then corrects the sum. **Port this exactly and add a property test.**
8. **`left`:** at most one identifier may use it, otherwise "multiple identifiers with 'left' distribution". It gets `amountLeft` truncated.
9. **Balance:** if `Σresult ≠ total`, add the difference to the **largest** result.
10. **Emit legs** in the caller's order. A repeated identifier is emitted once. Each leg gets a new `txn_` ID and `parent_transaction` = the original, and its `transaction_id` is written back into the request's distribution entries.

**As built (ticket 10):** current Jblink (`processFixedDistributions`) subtracts each fixed amount from `amountLeft` and refuses a fixed amount above the remainder ("fixed amount exceeds remaining transaction amount"); step 7's "fixed amounts not subtracted" describes an older Jblink and contradicts Jblink's own `TestCalculateDistributionsPrecise` ("Fixed and Percentage" gives `left` 300, not 500). The port follows current Jblink. It also refuses, with `TXN_INVALID_DISTRIBUTION`, more than one `left` entry anywhere (Jblink only catches a `left` identifier that already has a share), a negative `left` share (fixed plus percentages above the total), and an allocation whose shares are all zero so the total cannot be placed. Sync legs are referenced `<ref>_<n>` (Jblink's direct path uses `<ref>-<n>`).

**Tie-breaking (deterministic, a requirement for Java):** when several shares are equally "largest", pick the **first in request order**. Jblink iterates a Go map here, which is non-deterministic.

**Acceptance criteria**
- **SP-1:** For every valid input, Σ leg amounts == total. Verify with a jqwik property test.
- **SP-2:** WHEN both `sources` and `destinations` are sent THE SYSTEM SHALL reject with `TXN_VALIDATION_ERROR`.
- **SP-3:** WHEN the same balance appears as both source and a destination leg THE SYSTEM SHALL reject (`api/model/model.go:191`).

## 6. Funds and overdraft check
Port of `model/model.go:160-212`.
```
if allow_overdraft && overdraft_limit == 0:          return OK            // unlimited overdraft
available = source.balance − source.inflight_debit_balance
if enable_queued_checks or skip_queue:                                    // D-14
    available −= queued_debit(source)
if available >= amt:                                 return OK
if overdraft_limit > 0:
    limitMinor = round_half_up(overdraft_limit × precision)               // decimal math
    if available − amt >= −limitMinor:              return OK
    throw OverdraftLimitExceededException            // TXN_INSUFFICIENT_FUNDS code, message "overdraft limit exceeded"
throw InsufficientFundsException                     // TXN_INSUFFICIENT_FUNDS
```
- An overdraft limit applies even when `allow_overdraft=false`, provided `overdraft_limit > 0`. This matches Jblink.
- `@World` and other indicator sources get no special treatment. Callers must send `allow_overdraft: true` to fund from them.
- **Sync path guard [DEVIATION D-14]:** a `skip_queue` request bypasses the queue, so without this guard it could spend funds that earlier queued debits on the same source are waiting for, and those queued debits would then be rejected even though they were accepted first. The sync path therefore always subtracts `queued_debit(source)` (§9), computed inside the balance lock (§4 step 5). The worker path keeps Jblink's behaviour and subtracts it only when `enable_queued_checks` is on. A queued row does not count against itself, because the worker applies the queue copy and `queued_debit` excludes parents that already have a child. Together with CG-4 (04 §1), this means queued debits on a source are never starved by later sync debits.
- The guard costs one indexed aggregate per sync request (index `(source, currency, created_at) WHERE status='QUEUED'`, 02 §2.7). Balances with no queued work pay almost nothing.

**Acceptance criteria**
- **TE-4:** WHEN a `skip_queue=true` debit is checked for funds THE SYSTEM SHALL subtract the source balance's `queued_debit`, whatever `enable_queued_checks` says, and SHALL reject with `TXN_INSUFFICIENT_FUNDS` if what remains does not cover the amount (allowing for overdraft rules).
- **TE-5:** WHEN a queued debit was accepted before a later `skip_queue` debit on the same source THE SYSTEM SHALL NOT reject the queued debit for insufficient funds caused by the later sync debit.

## 7. Inflight (two-phase) transactions
Port of `transaction_inflight.go`.

| Rule | Detail |
|---|---|
| IF-1 | Applying an inflight transaction moves `amt` into `inflight_debit` on the source and `inflight_credit` on the destination. The row is stored as INFLIGHT |
| IF-2 | **Commit** with `amount`, or nothing for the full remainder: `remaining = precise_amount − Σ(APPLIED children)` (`database/transaction_inflight.go:37`). If `commit > remaining` → `TXN_COMMIT_AMOUNT_EXCEEDED`. If `remaining == 0` → `TXN_ALREADY_COMMITTED` |
| IF-3 | Commit effect, per balance: `inflight_debit −= x; debit += x` and `inflight_credit −= x; credit += x`. The balance must hold enough inflight funds, otherwise `TXN_INSUFFICIENT_FUNDS` ("insufficient inflight …") (`model/model.go:235-264`) |
| IF-4 | **Void:** releases the uncommitted remainder. `inflight_debit −= r` and `inflight_credit −= r`. Writes a VOID child. If a VOID child already exists → `TXN_ALREADY_VOIDED`. If nothing remains → error (`model/model.go:267-286`) |
| IF-5 | Commit and void each insert a **new child row** with `parent_transaction` = the inflight transaction and a new `txn_` ID. The reference is the caller-supplied value, else `ref_<uuid>`, or for a queued action the deterministic `<leg_txn_id>_<commit\|void>_<actionId>` |
| IF-6 | Target not INFLIGHT → `TXN_NOT_INFLIGHT`. An invalid `status` value → `TXN_INVALID_STATUS_ACTION` |
| IF-7 | **Queued action (default):** enqueue on the `inflight-commit` queue with task ID `inflight-action:<txnId>`. Return **200** with the still-INFLIGHT parent plus `"queued": true`. If another action is already pending for the same transaction → **409** |
| IF-8 | **Idempotency:** the request `reference` serves as the action ID. Repeating the same action and reference **replays the earlier result** |
| IF-9 | `skip_queue=true` runs synchronously and returns the child row |
| IF-10 | **Bulk parent:** passing a `bulk_…` ID commits or voids every inflight leg in the batch |
| IF-11 | **Auto-expiry:** at `inflight_expiry_date` the remainder is voided. **Auto-commit:** at `inflight_commit_date` the remainder is committed. Both are delayed Redisson tasks (04 §5). Non-retryable failures (for example, already voided) are acknowledged, not retried |
| IF-12 | **Bulk inflight:** `POST /transactions/inflight/bulk/{commit\|void}`, at most 100 items. Runs on a bounded pool of 4–16 workers. Per-item result codes: `NOT_FOUND`, `ALREADY_VOIDED`, `ALREADY_COMMITTED`, `NOT_INFLIGHT`, `INVALID_AMOUNT`, `LOCKED`, `INTERNAL_ERROR`, `QUEUED`, `ALREADY_QUEUED` |

**As built (ticket 24):**
- IF-10: a `bulk_…` id names every INFLIGHT leg whose `parent_transaction` is the batch (and the queue copies of its QUEUED items), as any parent does (ticket 20). Each leg follows the single-action rules; an `amount` or `precise_amount` is committed on **every** leg (Jblink `InflightWorker`), converted with each leg's precision; a leg that cannot take it is skipped while the others settle (Jblink answers an error after committing them).
- IF-12: each item is one single action without a reference (its own action lock, balance locks, DB transaction, child, outbox rows and `ledger.inflight.commit.total`/`.void.total`). Codes come from the error code: `TXN_NOT_FOUND`→`NOT_FOUND`, `TXN_ALREADY_VOIDED`, `TXN_ALREADY_COMMITTED`, `TXN_NOT_INFLIGHT`, `TXN_INVALID_AMOUNT`/`TXN_COMMIT_AMOUNT_EXCEEDED`→`INVALID_AMOUNT`, `GEN_RESOURCE_LOCKED`→`LOCKED`, anything else `INTERNAL_ERROR`. Queued mode: `queued`/`QUEUED`, or `ALREADY_QUEUED` when an action is pending; both count as succeeded. An id of another tenant is `NOT_FOUND`.
- Pool (04 §9): `ledger.bulk.inflight.workers` (8, 4–16) per request, and at most `ledger.bulk.inflight.max-concurrent` (16, capped at the Hikari pool size) items per node at once. Metric `ledger.inflight.bulk.items.total{action,result}`.
- The request is refused whole (400) when it has 0 or more than 100 items, an item has no id, or a commit amount fails the single-commit checks (`Money.isBounded` first; `transactions[i]: …`, `details.index`), dry run or not. With `dry_run` the items are then previewed (§10); an item's own `dry_run` on a request that is not a dry run is refused with 400 (`transactions[i]: dry_run applies to the whole request…`).

## 8. Refunds (`POST /refund-transaction/{id}`)
Port of `transaction_refunds.go`.

- Only `APPLIED` or `VOID` originals can be refunded. Any other status → `TXN_INVALID_STATUS_ACTION`.
- If the original was already refunded (a child exists with the same parent and swapped source and destination) → `TXN_ALREADY_REFUNDED`. Refunds of the same transaction are serialized with a lock on `refund:<txnId>`.
- The refund transaction:
  - New ID; `reference = <original_txn_id>_refund`; `parent_transaction` = the original.
  - Source and destination swapped; `allow_overdraft = true`.
  - Status reset, so it goes through the normal record flow (queued unless `skip_queue`).
- If the original is VOID, the refund is created as **inflight**.
- Options in the body: `skip_queue`, `description` (replaces the original's), `meta_data` (merged over the original's; new keys win), `dry_run`.
- **Split or bulk parent:** every child leg is refunded. Legs already refunded are skipped. The call succeeds if at least one leg was refunded, or if all were already refunded.
- A transaction that is still queued can be refunded. The refund goes onto the queue behind it.
- **As built (ticket 22):**
  - A QUEUED or SCHEDULED row and its queue copy `<ref>_q` are one refund unit, locked as `ledger:{tenant}:lock:refund:{queued row id}`. Refunding either id refunds the copy once the worker has applied it; the already-refunded check covers children of both.
  - Still QUEUED (no copy yet, not inflight): the refund is always queued, even with `skip_queue`, and its ENQUEUE event is partitioned and ordered by the **original's** source, so the worker meets it after the original. The worker holds it back (`GEN_CONFLICT`, retried) until the original's copy exists, and rejects it (`TXN_VALIDATION_ERROR`) if that copy is not APPLIED. A SCHEDULED original, or a queued hold, is `TXN_INVALID_STATUS_ACTION`.
  - An id with no row of its own but with children (split or bulk parent) refunds each child, located by `parent_transaction` only. A leg already refunded or in a non-refundable status is skipped. Nothing refunded and something already refunded → `TXN_ALREADY_REFUNDED` (Jblink's behaviour); legs refunded plus a fatal leg failure → `GEN_CONFLICT`.
  - An INFLIGHT row is `TXN_INVALID_STATUS_ACTION` even when it has commit children; refund the commit child by its own id.
  - The refund has `overdraft_limit = 0` (unlimited), effective date now, and no schedule or inflight dates. `dry_run` previews the refund (§10); `RefundService.refund` itself refuses a dry-run request rather than refunding.

## 9. Queued balances
`GET /balances/{id}?with_queued=true`, the funds check when `enable_queued_checks` is on, and the sync-path funds check always (D-14, §6).
- `queued_debit` = Σ `precise_amount` of QUEUED rows where `source = id`, excluding rows that have a child in APPLIED, REJECTED, VOID or INFLIGHT.
- `queued_credit` is the same with `destination = id`, excluding rows whose `source = id`.
- Source: `database/transaction_queue.go:34`.

## 10. Dry run
Applies to single, bulk, inflight-update, bulk-inflight and refund requests. Port of `transaction_dryrun*.go`.
- Runs validation, indicator resolution (virtual, with no auto-create), splits, the currency check and the funds check. It persists **nothing**, writes **no** outbox rows and takes **no** locks.
- Always returns **200**. A projected failure still returns 200, with `would_apply=false` and `rejection.code` set to the code a real call would return.
- Response shape (`model/transaction_preview.go`):
  - `{dry_run:true, would_apply, rejection:{code,reason,message}, operation, status, reference, currency, amount, precise_amount, precision, balances:[{balance_id, role, currency, virtual, current_*, resulting_*}], legs:[…], notes:[…]}`
  - Bulk adds `{cumulative, atomic, results:[…]}`. The cumulative view applies items in order against the projected balances.

**As built (ticket 25):** `DryRunService` (`DryRunServiceImpl`, a facade over one previewer per endpoint: `TransactionPreviewer`, `SplitPreviewer`, `RefundPreviewer`, `InflightPreviewer`, `BulkPreviewer`, `BulkInflightPreviewer`; reads through `PreviewReader`, projection in `service.domain.PreviewBalances`). Where a preview mirrors the real path it calls the same code: `SplitLegs.rows` for split legs, `InflightServiceImpl.settleEachNow`, `replayAll` and `preValidate` for inflight actions, `InflightSettlement.settleAmount` for each leg.
- Endpoints: `POST /transactions` (single and split), `POST /refund-transaction/{id}`, `PUT /transactions/inflight/{id}` (which ignored `dry_run` and settled for real until ticket 25), `POST /transactions/bulk`, `POST /transactions/inflight/bulk/{commit|void}`. The request is validated exactly as a real one first, so a malformed request is the same 400 body; and, as in Jblink (`transaction_dryrun_parity_test.go`), an unknown balance or target transaction is the real call's 404 (`BAL_NOT_FOUND`, `TXN_NOT_FOUND`). Everything the ledger's state decides is a 200 preview with `would_apply=false` and `rejection {code, reason, message}`: funds and overdraft, currency (D-1) and precision (D-15), `TXN_INVALID_AMOUNT`, `TXN_INVALID_DISTRIBUTION`, a used reference (`TXN_DUPLICATE_REFERENCE`; with replay on, `TXN_IDEMPOTENCY_MISMATCH`), a settled or voided hold, `TXN_COMMIT_AMOUNT_EXCEEDED`, a pending queued action (`GEN_CONFLICT`), `TXN_ALREADY_REFUNDED`, `TXN_INVALID_STATUS_ACTION`. In a bulk preview every failure, a missing balance or id included, is that item's rejection.
- Nothing is written, locked, enqueued or reserved: no transaction, journal, outbox or balance row, no `version` change, no Redis lock, pending marker or queue entry, no indicator balance (an unknown `@indicator` is `virtual: true`, projected from zero in the transaction's currency and precision). Reads use their own read-only transactions; the queued-action check reads the pending marker and never sets it.
- Checks run in the real path's order with the real path's rules (`TransactionPreparer`, `SplitAllocation`, `Refunds`, `InflightLegs`, `InflightSettlement`, `FundsCheck`, `BalanceChecks`). The funds check uses the rule of the path the request would take (D-14): with `skip_queue` it subtracts the source's `queued_debit` (ticket 16), as the sync write does; without it the projection is the worker's outcome, which subtracts it only under `enable-queued-checks`. `current_available`/`resulting_available` = balance − inflight debit − the queued debit that check uses.
- Shape: every key is always present (`null` or `[]` when it does not apply); amounts are JSON numbers, `amount` the exact decimal. `status` is the status the row would end in (APPLIED, INFLIGHT, or VOID for a void) and `null` when `would_apply` is false (Jblink `Finalize`). `rejection.reason` is `insufficient_funds`, `overdraft_limit`, or the code without its prefix in lower case. A request whose reference already holds the same request (replay on) answers `would_apply=false` with no rejection and a note naming the stored transaction: a real call replays it and moves nothing.
- Splits: legs carry `identifier`, `role`, `reference` (`<ref>_<n>`), `precise_amount`, `amount`, from the real allocation, so they sum to the total. With `skip_queue` the legs run in order against one working set, a zero leg is dropped, and the projection stops at the first failing leg (a note says the legs before it stay applied, or are refunded/voided when atomic). Queued, the legs are accepted together (balances, currency, precision, references) and then each is projected on its own, a zero leg refused as the worker refuses it.
- Bulk: `cumulative` when every item runs synchronously; items are then projected in order against one working set, each item's `balances` are its step, the batch `balances` the combined effect, and the projection stops at the first failing item (later items are `would_apply=false` with a "not attempted" note). Otherwise each item is projected independently and the batch has no `balances`. References are checked against the database and earlier items. `run_async` and atomic compensation are notes. Bulk inflight items are always independent; a repeated id is a note.
- Inflight: `operation` is `commit` or `void`; a multi-leg target lists each leg settled; a void notes an ignored amount; without `skip_queue` the reference replay, `preValidate` and the pending-action rule run first, then the worker's settlement.
- Metric `ledger.transaction.dry_run.total{endpoint, would_apply}`; no tenant-identifying or PII tags.

## 11. Bulk transactions (`POST /transactions/bulk`)
Port of `transaction_bulk.go`.

| Rule | Detail |
|---|---|
| BK-1 | 1–10,000 items. Empty → `TXN_BULK_EMPTY`; more → `TXN_BULK_LIMIT_EXCEEDED`. The batch ID `bulk_<uuid>` becomes each item's `parent_transaction`, and `meta_data.sequence = i+1` |
| BK-2 | The top-level `inflight`, `skip_queue` and `atomic` flags apply to every item |
| BK-3 | **Synchronous** (default): items are processed **serially in order**. The response is 201 `{batch_id, status: "applied"\|"inflight", transaction_count}` |
| BK-4 | **Atomic** failure: every item already processed is rolled back, **APPLIED with a refund and INFLIGHT with a void**. The response is an error `{error, batch_id, error_detail}`. A Redis key `atomic-batch:<tenant>:<batch>` tracks failure, so items still queued are rejected |
| BK-5 | Non-atomic failure: earlier items stay applied, and the error message says so |
| BK-6 | `run_async=true`: returns 202 `{message, batch_id, status:"processing"}`. At most **100** async batches run concurrently per node (a semaphore); beyond that → 429 `GEN_RATE_LIMITED`. Completion emits `bulk_transaction.applied`, `.inflight` or `.failed` |
| BK-7 | Bulk inflight is limited to 100 items |

**As built (ticket 23):**
- Size: `ledger.bulk.max-items` (default 10,000) bounds one request; the 5 MB body limit applies first. Items are validated one by one with the `POST /transactions` rules; the first invalid item answers 400 with `errors["transactions[i].<field>"]` and `error_detail.details.index = i`, and nothing is written. Every amount passes `Money.isBounded` there. A split item (`sources`/`destinations`) is held to the split rules and recorded as one item per leg, as Jblink `QueueTransaction` does: each leg (`<ref>_<n>`) has `parent_transaction` = the batch id and the item's `meta_data.sequence`, sync legs are applied in order (a zero leg dropped), and queued legs are stored QUEUED together and applied by the worker one by one. An atomic batch rolls back every leg like any item; a non-atomic one keeps the legs applied before a failing leg. A tracked async batch registers all of an item's legs at once (BK-6). `transaction_count` counts items, not legs. Fan-out is bounded: a split side carries at most 100 entries (400 `TXN_VALIDATION_ERROR` "at most 100 distributions are allowed", on `POST /transactions` too), and one bulk request at most `ledger.bulk.max-legs` (default 10,000) legs in all, a plain item counting one and a split item one per entry (400 `TXN_BULK_LIMIT_EXCEEDED`, checked before any item is validated or written, dry run included). These rules hold for a dry run too, which is then previewed (§10); an item's own `dry_run` on a batch that is not a dry run is refused with 400 (`errors["transactions[i].dry_run"]`), never ignored.
- Flags (BK-2): `inflight` and `skip_queue` set at the top apply to every item (an item may still set its own, so a batch can mix APPLIED and INFLIGHT items); `atomic` is the batch's flag and is written on every item, overriding the item's own value.
- Items: sync items through the sync applier, queued items as QUEUED rows with their own ENQUEUE event, both without a request fingerprint; `parent_transaction` = the batch id, `meta_data.sequence = i+1`. Queued items pass the 04 §7 admission check (once up front, and again per item).
- Atomic marks (ruling 9): `ledger:{tenant}:atomic-batch:{batch}` (failed) and `ledger:{tenant}:atomic-batch-rolled-back:{batch}`, TTL `ledger.bulk.mark-ttl` (7d); lock `ledger:{tenant}:lock:atomic-batch:{batch}`. Every item of an atomic batch, sync or queued, lands under the batch lock and is refused once the batch is marked failed; the request also re-checks the mark after its last item. A rollback marks first (retried; if the mark still cannot be saved the applied items are reversed anyway and the failure says the rollback is incomplete), then refunds APPLIED items and voids INFLIGHT ones (void reference `<item>_void_<batch>`) under the batch lock. A worker rejection of an atomic item marks the batch before the REJECTED row is written, then rolls the batch back once and writes `bulk_transaction.failed`. Recovery (ticket 17) rejects the stuck rows of a failed batch (`AtomicBatchCheck`).
- Failure body: `{error, batch_id, error_detail: {code, message, details: {batch_id}}}` with the failing item's code (Jblink). Messages follow Jblink's `batchFailureMessage`; a mixed batch says `N applied transaction(s) ... refunded and M inflight transaction(s) voided`.
- Async: virtual threads, at most `ledger.bulk.async-max-concurrent` (100) per node, else 429 `GEN_RATE_LIMITED` with `Retry-After: 1`. The outcome is a ledger event (`LedgerEventSink`, a no-op until jledger ticket 10; it was a `WEBHOOK` outbox row before ticket 03), aggregate `bulk`/batch id, dedup `bulk_transaction.<status>:<batch>`, payload `{event, batch_id, status, timestamp, transaction_count | error}`. A batch gets exactly one outcome event. A sync-only or non-atomic async batch reports when its request finishes (for a non-atomic queued batch, "applied" means every item was queued, as in Jblink). A queued atomic async batch is tracked (Jblink `trackQueuedAtomicBatch`): `ledger:{tenant}:atomic-batch-progress:{batch}` holds its size and recorded-item count and `ledger:{tenant}:atomic-batch-pending:{batch}` its queued rows not yet landed; each queued row is registered before it is enqueued, each sync item after it applied. The worker (or recovery) landing the last row, or the request itself when its last item was sync, reports `bulk_transaction.applied` (or `.inflight`) once, under `ledger:{tenant}:atomic-batch-reported:{batch}`, and never for a batch marked failed; a rejection reports `bulk_transaction.failed` instead.
- Atomic split (03 §5): a sync split with `atomic: true` refunds (or voids) its applied legs before the failing leg's error is returned.

## 12. Historical balance (`GET /balances/{id}/at`)
Port of `database/balance.go:1640-1800`.

Runs in a READ ONLY, REPEATABLE READ transaction with a 30 s timeout. `timestamp` is RFC 3339 and is **converted to UTC** first.

1. **Start point:**
   - If `from_source=true`, or no snapshot exists: start from 0 with `lastTxSeq = 0`.
   - Otherwise: the latest snapshot with `snapshot_time ≤ t` and a non-null `last_tx_seq`. Start from its credit and debit, with `lastTxSeq = snapshot.last_tx_seq`.
2. **Replay:**
```sql
SELECT precise_amount, source, destination, (id <= :seq) AS in_snapshot
FROM ledger.transactions
WHERE (source = :bal OR destination = :bal) AND status = 'APPLIED'
  AND ( (id >  :seq AND effective_date <= :t)       -- not in snapshot, effective by t → add
     OR (id <= :seq AND effective_date >  :t) )     -- in snapshot but backdated after t → subtract
ORDER BY effective_date
```
   For each row: `amt = in_snapshot ? −amt : amt`. If source = bal, `debit += amt`; if destination = bal, `credit += amt`.
3. **Return** `{balance:{balance: credit−debit, credit_balance, debit_balance, currency, balance_id}, timestamp, from_source}`. Inflight values are **not** reconstructed.
4. **Errors:** an invalid timestamp → `BAL_INVALID_TIMESTAMP`; an unknown balance → `BAL_NOT_FOUND`.

### Snapshots (`POST /balances-snapshots?batch_size=1000`)
- Runs asynchronously and returns 200 `{message}`. A daily scheduled job (`@Scheduled`, ShedLock-guarded) also runs it.
- For each balance (processed in batches) it writes **at most one snapshot per UTC day**:
  - All six balance fields, with `snapshot_time = now()`.
  - `last_tx_seq = MAX(transactions.id)` over APPLIED rows touching the balance, and `last_tx_id` = that row's `transaction_id`.
- Write the snapshot while holding the balance lock, or in a REPEATABLE READ transaction, so the values and `last_tx_seq` are consistent.
- **Watermark (verified in the 26–40 final review):** the watermark stays `transactions.id`; no other sequence is needed. The snapshot reads the balance row and its `MAX(id)` in one statement, so both come from the same committed state. Every writer of an APPLIED row (`TransactionWriter`, `InflightActionWriter`, `QueuedBatchWriter`) runs the balance `UPDATE … WHERE version = ?` first, which takes the balance's row lock until commit, and inserts the row (drawing its `id`) after that. So, per balance, ids are drawn in commit order: a row still uncommitted when a snapshot is taken always gets an id above that snapshot's `last_tx_seq`, and replay adds it. **Invariant for future writers:** update the balance before inserting the row it moves. `BalanceSnapshotServiceIT.aWriteUncommittedWhileTheSnapshotIsTakenIsReplayedAfterIt` pins this interleaving.

## 13. Hash chain (optional; `ledger.transaction.hashchain.enabled`)
Port of `chain_worker.go` and `model/chain.go:53`.

- A background job (leader-elected, every `poll-interval`, default 5 s) seals rows older than `trailing-delay` (default 30 s). It works in batches of up to 1,000 rows, with at most 50 batches per tick, **per tenant**.
- Under `SELECT … FROM chain_state WHERE tenant_id=? FOR UPDATE`, rows with `chain_seq IS NULL` are processed in `id` order:
  - `chain_seq = last_seq + 1`
  - `chain_prev_hash = head_hash`
  - `chain_hash = sha256_hex(prev|transaction_id|source|destination|amount|precise_amount|currency|status|reference|created_at RFC3339Nano UTC)`
- `verify-chain` (a CLI command and an admin endpoint) replays from genesis and reports the first divergence.
- Metrics: `ledger.chain.backlog`, `ledger.chain.head_seq`, `ledger.chain.lag_seconds`.

## 14. Rejection
Port of `transaction_rejection.go:34`.
- A rejected queue copy is inserted with `status=REJECTED` and `meta_data.jblink_rejection_reason=<message>`. The ledger event `transaction.rejected` is emitted to `LedgerEventSink`.
- Balances are unchanged.

## 15. Transaction metadata updates
- `POST /{txn_id}/metadata` performs a shallow merge (new keys win).
- The keys `inflight`, `atomic`, `allow_overdraft` and `overdraft_limit` are **ignored** on update. They are server-owned (Jblink commit f10b7a2).
- Emits `transaction.metadata.updated` and an index refresh.
