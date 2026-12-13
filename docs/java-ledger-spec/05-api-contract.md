# 05: HTTP API Contract (Jblink-compatible)

## 1. Conventions
| Rule | Detail |
|---|---|
| API-0 | **Required role per endpoint group** (07 §4). `poster`: `POST /transactions`, `POST /transactions/bulk`, `PUT /transactions/inflight/{id}`, the inflight bulk commit/void routes, `POST /refund-transaction/{id}`, `POST /transactions/recover`; also `POST /balances`, `POST /balances-snapshots` and `POST /{id}/metadata` (see `Role` and `ScopeMatrix`). `reader`: every `GET` route and the read-query `POST /*/filter` routes, including `GET /events`. `ops_recon`: `/reconciliation/**` (uploads, matching rules, runs). `admin`: every route, including `/admin/**` and the writes no other role has: `POST`/`PUT` ledgers and `POST`/`PUT`/`DELETE` balance monitors. A missing or untrusted identity is 401 `AUTH_MISSING_PRINCIPAL`; a known identity without the role, or an unknown identity, is 403 `AUTH_INSUFFICIENT_PERMISSIONS` |
| API-1 | Paths, methods, status codes and JSON field names MUST match Jblink exactly (source: `api/api.go:46-149`). The paths have **no** version prefix; this is intentional, for compatibility |
| API-2 | JSON uses **snake_case**: `spring.jackson.property-naming-strategy=SNAKE_CASE` |
| API-3 | Timestamps are RFC 3339 (`2006-01-02T15:04:05Z07:00`), serialized in UTC with `Z`. Inputs accept any offset. An unset date is left out of every response, never sent as `null` or Go's zero time (D-23) |
| API-4 | Integer amounts (`precise_amount`, `balance`, …) are serialized as **JSON numbers**, never strings. `BigInteger` stays exact through Jackson |
| API-5 | Jblink's `omitempty` behaviour: omit fields that Jblink tags `omitempty` when they are empty, using `@JsonInclude(NON_EMPTY)` per field. Never omit non-omitempty fields; for example `transaction.amount` is always present (`balance.identity_id` was removed with identities, D-105.1) |
| API-6 | **Caller identity:** there are no auth headers for clients to send. Every caller connects with **mTLS** (mutual TLS: both sides show a certificate) to the proxy in front of the ledger (Istio sidecar in production, Envoy on port 8443 in docker compose). The proxy forwards the verified client certificate in `X-Forwarded-Client-Cert` (XFCC); the ledger reads the caller's SPIFFE ID (a URI name such as `spiffe://jblink.local/gateway` inside the certificate) from it and maps it to roles. See 07 and ADR 0005 |
| API-7 | **Unauthenticated:** `GET /` → `"server running..."`, `GET /health`. `GET /metrics` is served by the Actuator/Prometheus endpoint and protected with the metrics scrape token (07 §7) |
| API-8 | Request body limit: `max-request-body-size` (5 MB). Multipart upload limit: `max-upload-size` (256 MB). Exceeding either → 413 `GEN_PAYLOAD_TOO_LARGE` |
| API-9 | Every response carries the security headers in 07 §7 and an `X-Request-Id` (generated, or echoed from the request) |
| API-10 | OpenAPI 3.1 is published by springdoc at `/v3/api-docs` (when enabled), generated from the controllers. It MUST be compared against this document in CI |
| API-11 | **Actor:** the caller's SPIFFE ID is recorded as the actor in the audit trail and the transaction journal (07 §6). Whether `meta_data.JBLINK_GENERATED_BY` is still injected, and with what value, follows the code (`GeneratedByFilter`) |

As built (ticket 40, API-10):
- `/v3/api-docs` is public while `springdoc.api-docs.enabled` is true (the default) and off under profile `prod`, where the path answers 404. Swagger UI is off. `/metrics` and `/error` are left out of the document.
- Success codes come from `@ApiResponse` on the handlers that answer anything but a lone 200 (springdoc cannot see a status picked inside a `ResponseEntity`); a new handler with another success code needs one too.
- Response DTOs (`web.dto.response`) list every property without an omitting `@JsonInclude` as `required` (API-5). The document declares no client credential headers, because caller identity comes from the mTLS connection (API-6); `/admin/**` is tagged `extension`. Every operation's `default` response is the 06 §1 envelope (`ErrorResponse`, with the legacy `errors` key).
- The baseline derived from this document is `ledger-app/src/test/resources/contract/jblink-contract.json`; `OpenApiPublishingIT` (in `./gradlew check`) diffs the generated document against it and fails on a missing or extra operation, a changed success code, credential, tag or body type, and a renamed, retyped, newly required or no-longer-required field. Endpoints listed here but not built yet are `pending` entries (reported, not failed); once one lands its success code, credential and tag are checked at once, and its ticket replaces the entry with the generated one from `ledger-app/build/contract/generated-contract.json`. An API change therefore updates this document and the baseline together.

Every controller uses `@RestController`, `@Validated` request DTOs (records with Jakarta Bean Validation plus custom validators for the cross-field rules), and returns `ResponseEntity<…>` with the status codes below.

## 2. Ledgers
| Method & path | Request | Success | Notes |
|---|---|---|---|
| `POST /ledgers` | `{name*, meta_data}` | 201 Ledger | Ledger event `ledger.created` |
| `GET /ledgers/{id}` | — | 200 Ledger | 404 `LGR_NOT_FOUND` |
| `GET /ledgers` | `limit` (default 10), `offset`, query filters (§13) | 200 Ledger[] | |
| `POST /ledgers/filter` | FilterRequest (§13) | 200 Ledger[] or `{data,total_count}` | |
| `PUT /ledgers/{id}` | `{name}` | 200 Ledger | Only `name` can change |

## 3. Balances
| Method & path | Request | Success | Notes |
|---|---|---|---|
| `POST /balances` | `{ledger_id*, currency*, precision, indicator, meta_data}` | 201 Balance | Ledger event `balance.created`. See 01 §3.2 for the rules. `identity_id` is an unknown parameter (400 `BAL_VALIDATION_ERROR`, D-105.1). No PII in `meta_data` (Q8): products own personal data; Jblink stores no identities. |
| `GET /balances` | `limit` (10), `offset`, filters | 200 Balance[] | |
| `POST /balances/filter` | FilterRequest | 200 | |
| `GET /balances/{id}` | `include[]=ledger`, `with_queued=true` | 200 Balance | Adds the `queued_*` fields when `with_queued=true` |
| `GET /balances/indicator/{indicator}/currency/{currency}` | — | 200 Balance | `indicator` includes the `@` |
| `GET /balances/{id}/at` | `timestamp*` (RFC 3339), `from_source=true\|1` | 200 `{balance:{balance,debit_balance,credit_balance,currency,balance_id}, timestamp, from_source}` | 03 §12 |
| `POST /balances-snapshots` | `batch_size` (1000) | 200 `{message}` | Runs asynchronously |
| ~~`PUT /balances/{id}/identity`~~ | — | **Removed (D-105.1):** 404 `GEN_NOT_FOUND` | Was: `{identity_id*}` → 200 `{message:"Balance identity updated successfully"}`, built in the 26–40 final fix pass. Missing or blank `identity_id` 400 `GEN_VALIDATION_ERROR`; unknown identity 404 `IDT_NOT_FOUND`, then unknown balance 404 `BAL_NOT_FOUND`. |

`POST /balances` errors: a body rule (missing `ledger_id`/`currency`, a negative or fractional `precision`, a bad or non-general-ledger `indicator`, or a removed lineage field `track_fund_lineage` / `allocation_strategy`, which is an unknown parameter (D-16, D-102.2)) → 400 `BAL_VALIDATION_ERROR` with the legacy `errors` key. An unknown `ledger_id` → 400 `GEN_BAD_REQUEST` `"Invalid ledger ID"` (Jblink's foreign-key answer). A second indicator balance for the same currency → 409 `GEN_CONFLICT` `"Balance already exists for indicator '<indicator>' and '<currency>'"`.

Balance response: Jblink's `model.Balance` fields in Jblink's order. `indicator` and `ledger` are omitempty; Blnk's `identity_id` and `identity` are not returned (D-105.1); an unset `inflight_expires_at` is omitted (D-23, jledger Q17; Blnk sends Go's zero time). `precision` (D-15) is added, and omitted while unset. `include[]=ledger` and Gin's repeated `include=ledger` are both accepted.

## 4. Balance monitors
| Method & path | Request | Success |
|---|---|---|
| `POST /balance-monitors` | `{balance_id*, condition:{field*, operator*, value, precision*}, call_back_url, description, trigger}` | 201 Monitor |
| `GET /balance-monitors/{id}` | — | 200 Monitor (404 `BAL_MONITOR_NOT_FOUND`) |
| `GET /balance-monitors` | — | 200 Monitor[] |
| `GET /balance-monitors/balances/{balance_id}` | — | 200 Monitor[] |
| `PUT /balance-monitors/{id}` | Partial monitor. `description: ""` explicitly clears it | 200 `{message, precision_unchanged?}` |
| `DELETE /balance-monitors/{id}` | — | 200 `{message:"BalanceMonitor deleted successfully"}` |

## 5. Transactions
| Method & path | Request | Success |
|---|---|---|
| `POST /transactions` | RecordTransaction (§6.1) | 201 Transaction (QUEUED, SCHEDULED, APPLIED or INFLIGHT). With `dry_run`: 200 Preview. Repeated reference with a matching fingerprint: 200 stored Transaction with header `Idempotent-Replayed: true`; with a different fingerprint: 409 `TXN_IDEMPOTENCY_MISMATCH` (D-13, 03 §3.1). Lock timeout on `skip_queue`: 423 with `Retry-After` |
| `POST /transactions/bulk` | `{transactions*[] (≤10000), inflight, atomic, run_async, skip_queue, dry_run}` | 201 `{batch_id, status, transaction_count}`. With `run_async`: 202 `{message, batch_id, status:"processing"}`. With `dry_run`: 200 bulk preview `{dry_run, would_apply, cumulative, atomic, results, balances, notes}` (03 §10). Split items are refused (03 §11 as built) |
| `POST /transactions/filter` | FilterRequest | 200 |
| `POST /refund-transaction/{id}` | Optional `{skip_queue, description, meta_data, dry_run}` | 201 Transaction (the refund). With `dry_run`: 200 Preview of the reversal (03 §10) |
| `GET /transactions` | `limit` (20), `offset`, filters | 200 Transaction[] |
| `GET /transactions/{id}` | — | 200 Transaction |
| `GET /transactions/reference/{reference}` | — | 200 Transaction |
| `PUT /transactions/inflight/{txID}` | `{status*: "commit"\|"void", amount, precise_amount, skip_queue, reference, dry_run}` | 200 child Transaction. Queued: 200 `{…Transaction, queued:true}`. Pending conflict: 409 `GEN_CONFLICT`. As built (ticket 20): `precise_amount` wins over `amount`; an `amount` that rounds to 0 minor units is `TXN_INVALID_AMOUNT`; a reference reused for another action or amount is 409 `TXN_DUPLICATE_REFERENCE`; the child reference is the caller's reference when the action covers one leg (sync or queued), else `<leg>_<commit\|void>_<reference\|actionId>`, else `ref_<uuid>`. With `dry_run`: 200 Preview (`operation`, settled amount, both balances); nothing is settled or queued (03 §10) |
| `POST /transactions/inflight/bulk/void` | `{transaction_ids*[] (≤100), skip_queue, dry_run}` | 200 `{succeeded, failed, results:[{transaction_id, status:"succeeded"\|"failed"\|"queued", code, message}]}` |
| `POST /transactions/inflight/bulk/commit` | `{transactions*:[{transaction_id, amount?, precise_amount?}] (≤100), skip_queue, dry_run}` | as above. As built (ticket 24): `code`/`message` are omitted on success; codes are listed in 03 §7 IF-12; 400 for 0 or >100 items, a missing id or a bad amount (nothing is acted on); With `dry_run`: 200 bulk preview, one Preview per item (03 §10); an item's own `dry_run` without the top-level one is 400. `PUT /transactions/inflight/{bulk_id}` settles every leg of the batch (IF-10) |
| `POST /transactions/recover` | `threshold` (Go-style duration such as `5m` or `2h`; minimum 2m) | 200 `{recovered, threshold}` |

The response Transaction lifts `meta_data.inflight` into the top-level `inflight` field (`api/transactions.go:45`).

> **For API consumers:** which mode to use per flow (`skip_queue`, queued, inflight hold), retry rules and how to get the final status of a queued transaction are covered in [11-integration-profile.md](11-integration-profile.md).

### 6.1 RecordTransaction request
```json
{
  "amount": 100.50, "precise_amount": null, "precision": 100,
  "reference": "ref-001", "description": "payout", "currency": "USD",
  "source": "bln_…" | "@World", "destination": "bln_…",
  "sources": [{"identifier":"bln_…","distribution":"60%"}, {"identifier":"bln_…","distribution":"left"}],
  "destinations": null,
  "allow_overdraft": false, "overdraft_limit": 0, "inflight": false,
  "skip_queue": false, "atomic": false, "dry_run": false,
  "scheduled_for": "2026-12-01T10:00:00Z",
  "inflight_expiry_date": "…", "inflight_commit_date": "…",
  "effective_date": "…", "meta_data": {}
}
```
**Validation** (`api/model/model.go:227-380`). Any violation → 400 with the legacy `errors` key (06 §1):
- Exactly one of `amount` or `precise_amount`; it must be > 0, and `amount` has at most 15 significant digits.
- `precision` is an integer ≥ 0.
- `reference`, `description` and `currency` are required.
- `source` xor `sources`; `destination` xor `destinations`; only one side may be split.
- The source and the destination(s) are different, including split identifiers.
- Distributions are not negative.
- Dates are in RFC 3339 format.

### 6.2 Transaction response
`transaction_id, parent_transaction, amount, amount_string, precise_amount, precision, overdraft_limit, source, destination, reference, currency, description, status, hash, allow_overdraft, inflight, skip_queue, atomic, sources, destinations, created_at, effective_date, scheduled_for, inflight_expiry_date, inflight_commit_date, meta_data`

Fields Jblink marks `omitempty`: `precise_amount`, `amount_string`, `source`, `destination`, `description`, `sources`, `destinations`, `effective_date`, `scheduled_for`, `inflight_*`, `meta_data` (`model/transaction.go:56-85`).

As built (ticket 08):
- `POST /transactions` with `skip_queue: true` answers 201 with the single stored row (APPLIED). With `skip_queue` false or absent (ticket 13) it answers 201 with the QUEUED parent (`meta_data.QUEUED_PARENT_TRANSACTION` = its own id) once that row and its ENQUEUE outbox event are committed; balances move only when a partition worker applies the `<ref>_q` copy (ticket 14: APPLIED, or INFLIGHT with the inflight flag, with `parent_transaction` = the parent, which stays QUEUED; poll `GET /transactions/reference/{ref}_q`, 11 §6). A queued request naming an unknown balance or a mismatched currency or precision answers exactly as the sync path and stores nothing. With `scheduled_for` (ticket 18) the parent is stored and answered SCHEDULED instead, and its task waits in the delay ZSET `ledger:q:delayed` until `scheduled_for` (a past time is due at once); the worker then writes `<ref>_q` as for a QUEUED parent, and the parent stays SCHEDULED. `scheduled_for` is part of the replay fingerprint. With `skip_queue: true`, `scheduled_for` is stored but the transaction is applied at once, as in Jblink. With `inflight: true` (ticket 20) the sync row, or the queue copy, is INFLIGHT; a client `meta_data.QUEUED_PARENT_TRANSACTION` is dropped (server-owned, also on metadata updates); With `dry_run: true` (ticket 25) the request is validated as above and answered 200 with a Preview (03 §10); nothing is stored, locked or enqueued.
- Splits (ticket 10). A queued split (`skip_queue` false or absent; ticket 14) stores each leg `<ref>_<n>` as its own QUEUED row (`parent_transaction` = the original's ID, `meta_data.QUEUED_PARENT_TRANSACTION` = the original's ID, zero-amount legs included) with its own ENQUEUE event on the partition of that leg's source, all in one database transaction, and answers 201 with the original (not stored) in status QUEUED and each entry's leg `transaction_id`; the worker writes each leg's `<ref>_<n>_q`. As in Jblink only the legs are stored, so a queued split is not replayed either: a retry is 409 `TXN_DUPLICATE_REFERENCE` on `<ref>_1`. With `scheduled_for` (ticket 18) each leg is stored SCHEDULED, the original is answered SCHEDULED, and each leg's task waits in `ledger:q:delayed` until then. On the sync path (`skip_queue: true`): `sources` or `destinations` is a list of `{identifier, distribution, precise_distribution}` (strings, as in Jblink). 201 answers with the original transaction (not stored) in status APPLIED, without the split side's single field, and with the list echoed in request order, each entry carrying its leg's `transaction_id` (`""` for an identifier that got no leg, such as a zero fixed amount). Only the legs `<ref>_1..n` are stored, each with `parent_transaction` = the original's ID; a zero-amount leg is dropped. A failing leg returns its own error and earlier legs stay applied (ticket 23 adds rollback); a retry is 409 `TXN_DUPLICATE_REFERENCE` on `<ref>_1`. With replay on, the bare `<ref>` is looked up first with a fingerprint that includes the split lists as sent, so a split reusing a reference stored by a different request is 409 `TXN_IDEMPOTENCY_MISMATCH`; legs carry no fingerprint. Validation: both lists → `TXN_VALIDATION_ERROR` "a transaction can split either sources or destinations, not both"; a single side named among the split identifiers → "source and destination cannot be the same balance"; a negative entry → `TXN_INVALID_DISTRIBUTION` ("distribution at index N cannot be negative"). The allocation (03 §5) answers 400 `TXN_INVALID_DISTRIBUTION` with Jblink's messages ("total distributions exceed 100% or total amount", "fixed amount exceeds remaining transaction amount", "multiple identifiers with 'left' distribution", format errors), plus "distributions do not cover the transaction amount" when every share is zero. Distribution values outside `Money.isBounded` are format errors.
- Validation failures use the legacy `errors` key (a field → message map) with one code for the response: `TXN_PRECISION_NOT_INTEGER` for a fractional `precision`, else `TXN_INVALID_AMOUNT` for any `amount`/`precise_amount` rule (both or neither sent, ≤ 0, more than 15 significant digits, fractional `precise_amount`), else `TXN_VALIDATION_ERROR`. As in Jblink, `amount: 0` counts as not sent. All four dates must be RFC 3339; `effective_date` is checked like the others.
- Service errors use the standard `error` key: `TXN_INSUFFICIENT_FUNDS` (`"insufficient funds in source balance"` / `"transaction exceeds overdraft limit"`), `TXN_VALIDATION_ERROR` (`"currency mismatch: …"`, `"precision mismatch: …"`), 404 `BAL_NOT_FOUND` (`"Balance with ID '<id>' not found"`), 409 `TXN_DUPLICATE_REFERENCE` (`"reference <ref> has already been used"`), 409 `GEN_CONFLICT` (version check), 423 `GEN_RESOURCE_LOCKED` with `Retry-After: 1`.
- Response: Jblink's `model.Transaction` order. `parent_transaction` and `hash` are `""` when unset; `overdraft_limit` is always present (0 by default); `amount` is the exact `precise_amount / precision`, a non-terminating quotient rounded to 34 significant digits. `hash` uses the request's `amount` (`0` when only `precise_amount` was sent) and the source and destination as sent, exactly as Jblink hashes before resolving them.


## 7. Identities (removed)
> **Removed by jledger ticket 05 (D-105.1 identities).** The routes answer 404 `GEN_NOT_FOUND`; `V105.1__drop_identity_and_tokenization.sql` drops the table. The tokenize, detokenize and tokenized-fields routes and `PUT /balances/{id}/identity` are gone too, as are the `IDT_*` codes. No PII in `meta_data` (Q8): products own personal data; Jblink stores no identities.

## 8. Accounts (removed)
> **Removed by jledger ticket 04 (D-104.2 accounts).** The routes answer 404 `GEN_NOT_FOUND`; `V104.1__drop_accounts_and_index_events.sql` drops the table.

## 9. Metadata
`POST /{entity-id}/metadata`, with body `{meta_data*: {…}}` → 200 `{meta_data: <merged>}`.
- No PII in `meta_data` (Q8): products own personal data; Jblink stores no identities. This holds for every `meta_data` field (ledgers, balances, transactions, balance monitors, reconciliation) and for this endpoint.
- The entity type comes from the ID prefix (01 ID-4). An unknown prefix → `META_UNSUPPORTED_ENTITY`; a malformed ID → `META_INVALID_ENTITY_ID`; a missing entity → `META_ENTITY_NOT_FOUND`.
- Shallow merge; new keys win. Server-owned transaction flags are ignored (03 §15).
- Ledger event `<entity>.metadata.updated`, appended to `ledger_events` (jledger ticket 10, D-110.1).
- Spring routing: `@PostMapping("/{entityId}/metadata")`. It must not clash with any other single-segment POST path, because no other route has the shape `/{x}/metadata`.

As built (ticket 11):
- IDs are `<lowercase prefix>_<1-128 of [A-Za-z0-9_-]>`; anything else is 400 `META_INVALID_ENTITY_ID`. `txn_`, `ldg_` and `bln_` are wired; `idt_` (identities removed, D-105.1), `bulk_` (ticket 23) and every other prefix are 400 `META_UNSUPPORTED_ENTITY`. A missing entity is 404 `META_ENTITY_NOT_FOUND` (`"entity not found"`). A missing `meta_data` or a malformed body is 400 `GEN_MALFORMED_REQUEST`; a number outside `Money.isBounded` anywhere in `meta_data` is 400 `GEN_VALIDATION_ERROR`.
- The merge is one `UPDATE … SET meta_data = meta_data || :patch … RETURNING meta_data`, so concurrent updates keep each other's keys; the reply is the merged map that statement stored. A transaction patch drops `inflight`, `atomic`, `allow_overdraft` and `overdraft_limit` (in Java and again in SQL) and also reaches the rows whose `parent_transaction` is the ID (queue copy, legs, commits); when only such rows exist, the reply is the applied patch, as in Jblink.
- Each update publishes `MetadataUpdated` (entity, ID, patch, merged map) inside its transaction: it feeds the ledger event.

## 9a. Events (jledger ticket 10, D-110.1)
`GET /events?after=<seq>&limit=&type=` → 200 `{events: [{seq, event_id, type, aggregate_type, aggregate_id, payload, occurred_at}], next_cursor}`. Role `reader`.
- `after` (default 0) is the cursor: events with `seq > after`, in `seq` order. `seq` is one sequence for the whole ledger, gap-free from 1, and in commit order.
- `limit` 1 to 100 (default 20), as every list (D-17); `type` filters on the event name. A bad `after`, `limit` or an empty `type` → 400 `GEN_VALIDATION_ERROR`.
- `next_cursor` is the last `seq` returned, or `after` when the page is empty.
- `payload` is the snapshot at commit; `payload.event` is the name and, for `transaction.<status>`, `payload.data` is the transaction as committed (snake_case, exact amounts, unset dates left out).

## 10. Search (Typesense) (removed)
> **Removed by jledger ticket 04 (D-104.1 search).** The routes answer 404 `GEN_NOT_FOUND`; no `INDEX` outbox events are written, and `--ledger.command=reindex` is refused at start-up.

## 11. Reconciliation
| Method & path | Request | Success |
|---|---|---|
| `POST /reconciliation/upload` | Multipart `file` + `source`, **or** form/JSON `{url, source}` | 200 `{upload_id, record_count, source}` |
| `POST /reconciliation/matching-rules` | `{name*, description, criteria*:[{field, operator, value, pattern, allowable_drift}]}` | 201 MatchingRule |
| `PUT /reconciliation/matching-rules/{id}` | same | 200 MatchingRule |
| `DELETE /reconciliation/matching-rules/{id}` | — | 200 `{message:"Matching rule deleted successfully"}` |
| `POST /reconciliation/start` | `{upload_id*, strategy*, matching_rule_ids*[], grouping_criteria, dry_run}` | 200 `{reconciliation_id}`. Runs asynchronously |
| `POST /reconciliation/start-instant` | `{external_transactions*[] (≤10000), strategy, matching_rule_ids, grouping_criteria, dry_run}` | 200 `{reconciliation_id}` |
| `GET /reconciliation/{id}` | — | 200 Reconciliation |

- Upload (ticket 35): a multipart `file` wins over a `url` field. Neither gives 400 `RECON_UPLOAD_FAILED` "File upload failed". A missing column or an unreadable row (amount, date, field count) gives 400 `RECON_UPLOAD_FAILED` naming the row, and stores nothing. A URL body over the upload limit gives 413 `GEN_PAYLOAD_TOO_LARGE`; a non-2xx answer, a timeout or more than 5 redirects gives 500 `RECON_UPLOAD_PROCESSING_FAILED`.
- MatchingRule: `{rule_id, created_at, updated_at, name, description, criteria:[{field, operator, value, pattern, allowable_drift}]}`; absent text is `""` and absent drift `0`. Every reconciliation route needs role `ops_recon` (or `admin`).
- Runs (ticket 36): `start` needs `upload_id` and `strategy` (else 400 `GEN_MALFORMED_REQUEST`) and a non-empty `matching_rule_ids` (else 400 `RECON_MATCHING_RULES_REQUIRED`); an unknown rule is 404 `RECON_RULE_NOT_FOUND`; an unsupported strategy, or a missing or unsupported `grouping_criteria` for `one_to_many` (a transaction column or `meta_data.<key>`) or `many_to_one` (`id, amount, reference, currency, description, date, source`), is 400 `GEN_VALIDATION_ERROR`; any other failure is 500 `RECON_START_FAILED`. `start-instant` defaults the strategy to `ledger.reconciliation.default-strategy`, answers 400 `RECON_EXTERNAL_TXNS_REQUIRED` for an empty list, and 400 `GEN_VALIDATION_ERROR` for more than 10,000 entries, an entry without `amount` (≤ 18 decimals, ≤ 30 integer digits) or `date`, or a repeated `id`. Reconciliation: `{reconciliation_id, upload_id, status, matched_transactions, unmatched_transactions, is_dry_run, started_at, completed_at}`, `completed_at` null until completed; an unknown id is 404 `RECON_NOT_FOUND` "Reconciliation not found". The counts are match and miss rows (one per matched member in grouped strategies), recorded also in a dry run, which only skips the metadata stamp.

## 12. Admin
`/hooks` was removed by jledger ticket 03 (D-103.2): every `/hooks` route is 404 `GEN_NOT_FOUND` for every authenticated caller.

Every `/admin/**` route needs role `admin` (07 §4). There is no `?tenant=` parameter: the ledger is single-tenant (ADR 0005).

| Method & path | Request | Success | Auth |
|---|---|---|---|
| `GET /admin/verify-chain` | — | 200 a report on the ledger's one hash chain (03 §13): `verified`, `last_seq`, `head_hash`, and `broken_seq`, `broken_transaction_id`, `reason`, which name the first divergence and are null when intact | `admin` (ticket 32; same report as the `verify-chain` command) |
| `POST /admin/exports` | `{from, to, kinds?}` (ISO business dates in the business timezone `JBLINK_TIMEZONE`, both included; `kinds` ⊆ `transactions`, `balance_snapshots`, default both) | 202 `{export_id, from, to, kinds, trigger, status, bucket, object_keys, row_counts, error?, created_at, started_at?, completed_at?}`, status `pending`. Missing field → 400 `GEN_MISSING_PARAMETER`; bad date, `from` > `to`, range over `ledger.export.max-range-days` or unknown kind → 400 `GEN_VALIDATION_ERROR` | `admin` (jledger 17, D-117.2): streams CSV to MinIO/S3 under the configured prefix, one object per kind |
| `GET /admin/exports/{id}` | — | 200 the export as above; `status` pending → running → done (with `object_keys`, `row_counts`) or failed (with `error`). Unknown id → 404 `GEN_NOT_FOUND` | `admin` (jledger 17) |
| `POST /admin/self-recon/run` | — | 200 `{run_id, trigger, scheduled_for, started_at, finished_at, clean, balances_checked, drifting_balances, drifts: [{balance_id, fields: {<column>: {stored, recomputed}}}]}` (amounts minor units as strings): recomputes every balance from its transactions now and records `ledger.self_recon.completed` or `.drift` (D-112.1) | `admin` |

The webhook fields were removed by jledger ticket 03 (D-103.1): `webhook_url`, `webhook_secret` or `webhook_headers` in a request body is refused as an unknown parameter: 400 `GEN_VALIDATION_ERROR` (D-16), as tickets 02 and 05 do for their removed balance fields.

## 13. Filtering and pagination
Port of `api/filter_helper.go` and `internal/filter/`.

### 13.1 GET list query filters
- Pagination: `limit`, `offset`. Defaults: ledgers and balances 10, transactions 20. Maximum 100.
- Filters take the form `<field>_<op>=<value>`. Operators: `eq ne gt gte lt lte in between like ilike isnull isnotnull`.
  - `in` values are comma-separated (at most 100).
  - `between` uses `a|b`.
- Reserved parameter names (never treated as filters): `page, per_page, limit, offset, sort, order, order_by, logical_operator, include, with_queued, from_source, timestamp, owner, type`.
- Limits: at most 20 filters, values at most 1000 characters. A violation → 400 `GEN_VALIDATION_ERROR`, with the list of problems in `details` and `errors`.

### 13.2 `POST /{entity}/filter`
```json
{ "filters": [{"field":"status","operator":"eq","value":"APPLIED"},
              {"field":"meta_data.customer_id","operator":"eq","value":"c1"},
              {"field":"currency","operator":"in","values":["USD","EUR"]}],
  "logical_operator": "and", "limit": 20, "offset": 0,
  "sort_by": "created_at", "sort_order": "desc", "include_count": true }
```
- `limit` is 1–100, default 20. `sort_order` defaults to `desc`. `logical_operator` is `and` (default) or `or`.
- `include_count=true` → `{data:[…], total_count:n}`. Otherwise the response is a bare array.
- `meta_data.<key>` paths: the key must match `^[a-zA-Z][a-zA-Z0-9_]*$`. They compile to `meta_data->>'key'`, with a cast for numeric comparisons.
- `balance_id` on transactions is a virtual field meaning `source = x OR destination = x`. It supports only `eq ne in isnull isnotnull`.
- `indicator` on transactions is a virtual field matching rows whose source or destination balance has that indicator (Jblink `buildIndicatorCondition`); every text operator applies. Neither virtual field can be sorted on.
- A numeric operand outside `Money.isBounded` (scale beyond ±100 or more than 78 whole digits) is refused with 400 before it is bound or printed.
- `GET /transactions` (ticket 11) coerces like Jblink instead of refusing: a `limit` that is not a positive integer means 20, above 100 means 100, a bad or negative `offset` means 0. Rows always carry `precision` and `parent_transaction` (`""` when null); `skip_queue` reads back `false`.
- **Allowed fields** (`internal/filter/validation.go:70`). All of them are also sortable.

| Entity | Fields |
|---|---|
| transactions | transaction_id, parent_transaction, amount, currency, source, destination, balance_id, reference, status, created_at, effective_date, indicator, description, precision, meta_data |
| balances | balance_id, ledger_id, indicator, currency, balance, credit_balance, debit_balance, inflight_balance, inflight_credit_balance, inflight_debit_balance, created_at, meta_data |
| ledgers | ledger_id, name, created_at, meta_data |

**Implementation** (ruling A-8: no jOOQ): parameterised native SQL. `persistence.specification.FilterCompiler` compiles a `FilterQuery` against a per-entity `FilterSchema` whitelist (registered in `FilterSchemas`). Column names come only from the schema and are **never** taken from the request. Every value is a bound parameter, including the `meta_data` key, which is read with `jsonb_extract_path_text(meta_data, :key)`. `meta_data.<key> eq` compiles to `meta_data @> :doc::jsonb`. Numeric comparisons cast only values that look numeric, so other documents never fail the query. Equality on a timestamp field matches the whole unit of the given precision (Jblink `computeTimestampRange`). An unknown field, key, operator or sort field is refused with 400, never dropped. Errors from both GET and POST filters use the legacy shape: `errors` and `error_detail.details` each hold a list of `{param, message}`.
