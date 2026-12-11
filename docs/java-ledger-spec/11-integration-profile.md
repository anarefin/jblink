# 11: Integration Profile (Digital Wallet / MFS)

This file is for teams that **call** the ledger: wallet apps, payment orchestrators, USSD gateways, disbursement and settlement jobs. It explains which processing mode to use for each flow, and how to retry, get final status and reconcile safely. It is guidance, except where a rule points to a normative section elsewhere in the spec.

## 1. Choosing a mode
The ledger posts a transaction in one of three ways:

| Mode | Request | Response | Balance effect |
|---|---|---|---|
| **Sync** | `skip_queue: true` | 201 with the final row, APPLIED (03 §3 TE-3), or an error | Done before the response |
| **Sync hold** | `skip_queue: true, inflight: true` | 201 with an INFLIGHT row | Funds reserved before the response; committed or voided later (03 §7) |
| **Queued** (default) | `skip_queue` omitted | 201 with a QUEUED parent | Applied later by a worker, in source-partition FIFO order (04 §1 CG-4) |

The trade-off: **sync gives the caller certainty, queued gives the system throughput.** A sync request holds the locks on its source and destination balances while it runs, and waits up to `lock-wait-timeout` (3 s) for them (04 §2). The queued path can coalesce many transactions into one lock acquisition (04 §3.5).

**Rule of thumb.** Use sync when **a person is waiting** for a definite answer **and** the request only touches **cold** balances, such as individual customer wallets. Use the queued path when nobody is waiting, when volume is high, or when the request touches a **hot** balance, one that many transactions hit at the same moment (fee GL, VAT GL, large merchant wallet, distributor float, settlement pool).

## 2. Recommended mode per flow

| Flow | Mode | Why |
|---|---|---|
| P2P send money | Sync (or sync hold) | The user waits on screen or in a USSD session. Both balances are customer wallets |
| Cash-out at an agent | Sync hold, then commit when the agent confirms | Funds must be reserved before cash is handed over |
| Merchant payment, bill pay | Sync for the customer debit; see §4 if the merchant wallet is hot | The user needs an answer; a busy merchant is a hot destination |
| Fee, commission, VAT, cashback | Queued, or into sharded GLs (§4) | GLs are hot; nobody waits on these legs |
| Salary, bulk disbursement, government transfers | `POST /transactions/bulk` with `run_async: true`, then poll the batch | High volume, a hot source pool, nobody waits per item |
| Add money from a bank or card | Queued, triggered by the rail's confirmation | The result already arrives asynchronously from the external rail |
| Payout to a bank or another wallet provider | Sync hold → external call → commit or void | Funds must stay reserved until the external rail answers |
| Settlement, sweeps, end-of-day GL postings | Queued or bulk | Back-office work |
| Partner and merchant APIs | Queued, with the partner polling status | The usual way mobile-money platforms expose payments to third parties |

## 3. Hold then commit
For flows that depend on something outside the ledger (an agent, a bank, a biller):

1. **Hold:** `POST /transactions` with `inflight: true, skip_queue: true` and an `inflight_expiry_date` (for example now + 15 min). The response is INFLIGHT, the funds are reserved, and you can show the user success or "processing".
2. **Call the external party.**
3. **Commit** on success with `PUT /transactions/inflight/{id}` `{"status":"commit"}`, or **void** on failure with `{"status":"void"}`. Send a `reference` with the action: repeating the same action and reference replays the earlier result (03 §7 IF-8), so the call is safe to retry.
4. **Safety net:** if neither happens, `inflight_expiry_date` voids the hold automatically (IF-11). For flows that should succeed unless cancelled, use `inflight_commit_date` instead.

A queued commit (the default, without `skip_queue`) returns 200 with `queued: true` and finishes in the background. Use `skip_queue: true` on the commit only if the caller needs the committed child row in the response.

## 4. Fees and hot accounts
Partitions hash only the source balance (04 §3.1), so a hot **destination** is contended across the whole cluster. If every P2P posts a fee into one `@fee_gl`, every P2P waits on that lock. Under load this shows up as rising `ledger.lock.wait{path=sync}` and 423 responses (09 §2–3).

**Shard hot GLs.** Replace one `@fee_gl` with N indicator balances `@fee_gl_00` … `@fee_gl_15`, all in the same currency. Pick the shard with `hash(customer_id) mod N`, so a given customer always hits the same shard. Indicator balances are auto-created on first use (03 §3 step 3). For reporting, add up the N shard balances (each through `GET /balances/indicator/{indicator}/currency/{currency}`). Raise N if `ledger.lock.wait` for the shards keeps climbing.

**Posting the fee.** There are two patterns:

| Pattern | How | Use when |
|---|---|---|
| **A. One atomic request** (default) | Sync split from the customer: `destinations: [{identifier: <receiver>, distribution: "<amount>"}, {identifier: "@fee_gl_NN", distribution: "<fee>"}]` | You need principal and fee to succeed or fail together. Sharding keeps the fee lock cool |
| **B. Separate fee leg** | Queue the fee first (`<ref>_fee`, customer → `@fee_gl_NN`), then send the principal sync | Extreme volume. The queued-debit guard (03 §6, D-14) stops the sync principal from spending the funds the queued fee needs. If the principal fails, refund the fee (`POST /refund-transaction/{id}`) |

Note for pattern A: a sync split is outside idempotent replay in v1 (03 §3.1). On a timeout, look up `GET /transactions/reference/{ref}_1` before retrying.

The same reasoning applies to large merchant collection wallets and distributor floats: shard them, or route their credits through the queued path.

## 5. Retries and idempotency
- **One reference per business intent.** For example the order ID, or the wallet-app request ID. Never generate a new reference for a retry: that is how double debits happen.
- **Timeout, connection reset or 5xx:** retry with the **same body and reference**. If the first attempt was recorded, the ledger replays the stored row with 200 and `Idempotent-Replayed: true` (03 §3.1, D-13). If it wasn't recorded, the retry runs normally.
- **423 `GEN_RESOURCE_LOCKED`:** nothing was persisted. Wait for `Retry-After` (1 s), then retry with capped exponential backoff and jitter (for example 3 attempts, at most 5 s in total for a user-facing flow). If the attempts run out, tell the user to try again, or move the flow to the queued path.
- **409 `TXN_IDEMPOTENCY_MISMATCH`:** the reference was already used with a different amount, parties or flags. This is a client bug. Do not retry; alert instead.
- **4xx business rejections** (`TXN_INSUFFICIENT_FUNDS`, `TXN_VALIDATION_ERROR` and others): final. Do not retry.
- **429 / 503 `QUEUE_BACKPRESSURE`:** back off and retry with the same reference.

## 6. Final status of a queued transaction
The 201 response returns the QUEUED **parent**. The worker writes the outcome on a **queue copy** with reference `<ref>_q` and `parent_transaction` = the parent's ID (03 §1). The parent stays QUEUED. Do not poll it.

1. **Polling.** Jblink sends no webhooks (removed by jledger ticket 03, D-103.1). Call `GET /transactions/reference/{ref}_q`, or `POST /transactions/filter` on `parent_transaction`. A 404 means the transaction is not processed yet. Back off exponentially (for example 200 ms, then doubling up to 5 s) and stop at a timeout you define. Match the result to your business record with `reference` (strip `_q`) or `meta_data`. A rejection gives its reason in `meta_data.jblink_rejection_reason`.
2. **Event feed.** Or poll `GET /events?after=<cursor>&type=transaction.applied` (jledger ticket 10, D-110.1): the queue copy's `transaction.applied` (or `transaction.rejected`) event names the parent in `payload.data.parent_transaction`. Store `next_cursor` after each page.
3. **Never** report QUEUED rows as money moved (03 §1 reporting rule).

## 7. Reconciliation job
Run a scheduled job on the caller side:
- Find business records whose ledger transaction has been QUEUED longer than the expected lag (09 §3), or INFLIGHT past the external SLA.
- QUEUED: look up `<ref>_q`. If it is still missing, ask the ledger to re-drive it (`POST /transactions/recover?threshold=…`, 04 §6) and alert.
- INFLIGHT: check with the external party, then commit or void.
- Compare your recorded state with ledger state each day.

## 8. Anti-patterns
- Sync posting into one unsharded fee, VAT or merchant balance at high volume.
- Retrying with a new reference.
- Polling the QUEUED parent and waiting for it to change.
- Summing QUEUED rows into balances or statements.
- Mixing modes on a balance without understanding D-14: a sync debit is rejected if earlier queued debits have already claimed the funds. That is intended, and the response says so.
- Using sync for bulk jobs: one request per item, each holding locks, instead of `POST /transactions/bulk`.
