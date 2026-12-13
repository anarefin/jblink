/** Glossary shown in the drawer, on /glossary and as concept chips on feature pages. */
export interface Term {
  id: string; // kebab-case, referenced by FeatureSpec.concepts
  term: string;
  short: string; // one sentence
  long?: string; // optional extra paragraph; `code` allowed
  example?: string;
}

export const GLOSSARY: Term[] = [
  // ── Parties and containers ─────────────────────────────────────────────────────────────
  {
    id: 'ledger',
    term: 'Ledger',
    short: 'A named group of related balances, e.g. "Customer wallets".',
    long: 'Every balance belongs to exactly one ledger. Ledgers have a name and optional `meta_data`, and names do not have to be unique. The special general ledger (`general_ledger_id`) always exists and holds system balances such as `@World`.',
    example: '{ "name": "Customer wallets", "meta_data": { "env": "local" } }',
  },
  {
    id: 'general-ledger',
    term: 'General ledger',
    short: 'The one built-in system ledger, with the fixed id `general_ledger_id`.',
    long: 'It holds the indicator balances such as `@World` or `@cash`. Only balances in the general ledger may have an `indicator`. You never create it: `GET /ledgers/general_ledger_id` always works.',
    example: '{ "ledger_id": "general_ledger_id", "name": "General Ledger" }',
  },
  {
    id: 'balance',
    term: 'Balance',
    short: 'A container of money in one currency and one precision. Transactions debit and credit it.',
    long: 'A balance keeps running totals in minor units: `credit_balance`, `debit_balance` and `balance = credit_balance − debit_balance`, plus `inflight_*` totals for holds. It starts at zero and can go negative only when a transaction allows overdraft. Ids start with `bln_`.',
    example: '{ "balance_id": "bln_…", "ledger_id": "ldg_…", "currency": "USD", "precision": 100, "balance": 90000, "credit_balance": 100000, "debit_balance": 10000 }',
  },
  {
    id: 'indicator',
    term: 'Indicator',
    short: 'A human-readable name starting with `@` (like `@World` or `@cash`) for a balance in the general ledger.',
    long: 'Indicators are unique per currency, so `@cash` in USD and `@cash` in EUR are two balances. You can use an indicator anywhere a balance id is expected in `source` or `destination`. If it does not exist yet, Jblink creates it in the general ledger with the transaction\'s currency and precision.',
    example: '"source": "@World", "destination": "bln_…"',
  },
  {
    id: 'world',
    term: '@World',
    short: 'The conventional indicator balance for money entering or leaving the system from the outside world.',
    long: 'Funding a wallet is a transfer from `@World` to the wallet, and a payout is a transfer to `@World`. Because every transfer is double-entry, `@World` usually goes negative: its balance mirrors the total money brought in. Jblink gives it no special treatment, so a transfer from `@World` needs `allow_overdraft: true`.',
    example: '{ "source": "@World", "destination": "bln_alice", "amount": 1000, "currency": "USD", "precision": 100, "allow_overdraft": true, … }',
  },
  {
    id: 'double-entry',
    term: 'Double-entry',
    short: 'Every movement debits one balance and credits another by the same amount, so money is never created or lost.',
    long: 'A transaction always has a `source` (debited) and a `destination` (credited). Adding up all balances in a currency therefore always gives zero, with `@World` holding the negative side of money that came in from outside.',
  },

  // ── Money ──────────────────────────────────────────────────────────────────────────────
  {
    id: 'currency',
    term: 'Currency',
    short: 'The currency code of a balance or transaction, such as USD, EUR or a custom one like POINTS.',
    long: 'A balance holds exactly one currency, and a transaction\'s `currency` must match both its source and destination balances. Otherwise it fails with 400 `TXN_VALIDATION_ERROR` "currency mismatch". There is no currency conversion.',
    example: '"currency": "USD"',
  },
  {
    id: 'precision',
    term: 'Precision',
    short: 'The multiplier between a human amount and the stored integer, e.g. 100 for cents. It is not a number of decimal places.',
    long: '`precise_amount = round(amount × precision)`. So with `precision: 100`, `amount: 10.5` is stored as `1050`. It must be a whole number (else `TXN_PRECISION_NOT_INTEGER`), and an omitted or 0 precision means 1. A balance\'s precision is fixed once it is set, and later transactions must use the same one.',
    example: '{ "amount": 10.5, "precision": 100 }  →  "precise_amount": 1050',
  },
  {
    id: 'minor-units',
    term: 'Minor units',
    short: 'The smallest unit of a currency at a given precision, e.g. cents for USD at precision 100.',
    long: 'Jblink stores and compares all money as whole numbers of minor units, so there are no floating-point rounding errors. Balance totals (`balance`, `credit_balance`, …) and `precise_amount` are always in minor units.',
    example: '$1,000.00 at precision 100 = 100000 minor units',
  },
  {
    id: 'amount',
    term: 'Amount',
    short: 'The human-readable value of a transaction, such as 10.50.',
    long: 'Send exactly one of `amount` or `precise_amount`. Sending both, neither, a negative value, or more than 15 significant digits is `TXN_INVALID_AMOUNT`. Note that `amount: 0` counts as "not sent".',
    example: '"amount": 10.50',
  },
  {
    id: 'precise-amount',
    term: 'Precise amount',
    short: 'An amount given as a whole number of minor units, e.g. 1050 for $10.50 at precision 100.',
    long: 'Use `precise_amount` instead of `amount` when you already work in integers or need more than 15 digits. Responses always include both: `amount` is derived as `precise_amount ÷ precision`.',
    example: '{ "precise_amount": 1050, "precision": 100 }',
  },

  // ── Movements ──────────────────────────────────────────────────────────────────────────
  {
    id: 'transaction',
    term: 'Transaction',
    short: 'One immutable record that moves an amount from a source balance to a destination balance.',
    long: 'A transaction needs `amount` (or `precise_amount`), `precision`, `currency`, `reference`, `description`, `source` and `destination`. Its `status` is one of QUEUED, SCHEDULED, APPLIED, INFLIGHT, VOID or REJECTED. Transactions are never edited: corrections are new transactions, such as refunds. Ids start with `txn_`, and each carries a SHA-256 `hash` of its main fields.',
    example: '{ "amount": 100, "precision": 100, "currency": "USD", "reference": "order-42", "description": "Alice pays Bob", "source": "bln_alice", "destination": "bln_bob" }',
  },
  {
    id: 'reference',
    term: 'Reference',
    short: 'Your own unique name for a transfer, e.g. "order-42". It makes retries safe.',
    long: 'References are unique across the ledger. Sending the same reference again with the same body replays the original (200, `Idempotent-Replayed: true`). With a different body it is refused with 409 `TXN_IDEMPOTENCY_MISMATCH`. Jblink derives some references itself: `<ref>_q` for a queued transfer\'s applied copy and `<id>_refund` for a refund.',
    example: '"reference": "order-42"',
  },
  {
    id: 'idempotency',
    term: 'Idempotency',
    short: 'Doing the same request twice has the same effect as doing it once.',
    long: 'Networks fail, so clients retry. Jblink uses the `reference` as the idempotency key and stores a fingerprint of the request body. An identical retry returns the stored transaction instead of moving money twice. A different body under the same reference is a conflict, because the backend cannot know which one you meant.',
  },
  {
    id: 'queue',
    term: 'Queue',
    short: 'By default a transaction is accepted as QUEUED and applied moments later by a background worker.',
    long: 'The POST answers 201 with status QUEUED at once. A worker (on Redis streams) then checks funds and writes a copy with reference `<ref>_q`: APPLIED on success, or REJECTED for example for insufficient funds. Queuing absorbs bursts and avoids lock contention. Use `skip_queue: true` to apply synchronously instead.',
    example: 'POST → { "status": "QUEUED", "reference": "pay-1" }  …then GET /transactions/reference/pay-1_q → { "status": "APPLIED", "parent_transaction": "txn_…" }',
  },
  {
    id: 'skip-queue',
    term: 'skip_queue',
    short: 'A flag that applies the transaction synchronously inside the request instead of queuing it.',
    long: 'With `skip_queue: true` the response already says APPLIED (201), and a business failure such as insufficient funds comes back as an error right away (e.g. 400 `TXN_INSUFFICIENT_FUNDS`). The request waits for balance locks (3s by default) and answers 423 `GEN_RESOURCE_LOCKED` if it cannot get them.',
    example: '"skip_queue": true',
  },
  {
    id: 'dry-run',
    term: 'Dry run',
    short: 'Preview what a transaction would do without saving anything.',
    long: 'Send `dry_run: true` to get 200 with the would-be result and the resulting source and destination balances. No transaction is written, no balance changes, and the reference stays unused.',
    example: '"dry_run": true',
  },
  {
    id: 'inflight',
    term: 'Inflight (hold)',
    short: 'A transaction that reserves money now and is committed or voided later, like a card authorisation.',
    long: 'Send `inflight: true` and the transaction gets status INFLIGHT. The amount moves into the balances\' `inflight_debit_balance` and `inflight_credit_balance` and is no longer available to spend. Settle it later with `PUT /transactions/inflight/{id}`. An optional `inflight_expiry_date` voids it automatically when it passes.',
    example: '{ …, "inflight": true, "inflight_expiry_date": "2030-01-01T00:00:00Z" }',
  },
  {
    id: 'commit',
    term: 'Commit',
    short: 'Settling all or part of a hold, which actually moves the money.',
    long: '`PUT /transactions/inflight/{id}` with `{"status": "commit"}` commits what remains. Add `amount` for a partial commit. Each commit creates an APPLIED child transaction. Committing more than remains is `TXN_COMMIT_AMOUNT_EXCEEDED`.',
    example: '{ "status": "commit", "amount": 50.0 }',
  },
  {
    id: 'void',
    term: 'Void',
    short: 'Releasing what remains of a hold, so the reserved money becomes available again.',
    long: '`PUT /transactions/inflight/{id}` with `{"status": "void"}` cancels the uncommitted rest and records a VOID transaction. A voided hold cannot be committed or voided again (409 `TXN_ALREADY_VOIDED`).',
    example: '{ "status": "void" }',
  },
  {
    id: 'refund',
    term: 'Refund',
    short: 'A new transaction that reverses an earlier one by swapping its source and destination.',
    long: '`POST /refund-transaction/{id}` works on APPLIED (or VOID) transactions and creates a refund with reference `<id>_refund`. A transaction can be refunded only once: a second try is 409 `TXN_ALREADY_REFUNDED`. The original is never changed.',
  },
  {
    id: 'reversal',
    term: 'Reversal',
    short: 'The one way to correct money that is already posted: a new, linked transaction that moves the same amount back.',
    long: 'Posted money is append-only: Jblink (and its database) never edits or deletes a transaction. `POST /transactions/{id}/reverse` posts the opposite of an APPLIED transaction at once, with reference `<id>_reversal`, `parent_transaction` = the original and `meta_data.reversal_of` = the original id. A transaction is corrected once: a second reversal, or a reversal after a refund, is 409 `TXN_ALREADY_REVERSED`; reversing a reversal or a non-APPLIED transaction is 400 `TXN_INVALID_STATUS_ACTION`.',
    example: 'POST /transactions/txn_123/reverse',
  },
  {
    id: 'metadata-history',
    term: 'Metadata history',
    short: 'Every change to a record\'s meta_data, kept forever: who changed it, when, and the value before and after.',
    long: 'The database records one entry per change of a ledger, balance or transaction `meta_data`. Read it with `GET /{ledgers|balances|transactions}/{id}/metadata/history`, oldest first, paged with `limit` (1–100, default 20) and `offset`. `changed_by` names who made the change.',
    example: 'GET /balances/bln_123/metadata/history?limit=20&offset=0',
  },
  {
    id: 'event-log',
    term: 'Event log',
    short: 'Every change Jblink makes, recorded once, in order, forever: the pull-based replacement for webhooks.',
    long: 'Each change (for example `transaction.applied`, `ledger.created`, `balance.created`) writes one event in the same database transaction as the change, so a rolled-back change leaves no event. Events are numbered by `seq` (1, 2, 3, … with no gaps, in commit order; the number is given a moment after the commit, and `GET /events` always includes every committed change), never change and are never deleted. `payload` is a snapshot at that moment; for a transaction event `payload.data` is the transaction as saved. Read the log with `GET /events?after=<cursor>` (role `reader`).',
    example: 'GET /events?after=0&limit=20&type=transaction.applied',
  },
  {
    id: 'cursor',
    term: 'Cursor',
    short: 'A bookmark in the event log: the seq of the last event you have handled.',
    long: 'Start at 0. Each `GET /events?after=<cursor>` answer has `next_cursor`: store it once you have processed the page, and send it as `after` next time. An empty page means nothing new; the cursor stays the same and you ask again later. Because seq has no gaps, a consumer that always resumes from its stored cursor never misses an event.',
    example: '{ "events": [ … ], "next_cursor": 42 }',
  },
  {
    id: 'overdraft',
    term: 'Overdraft',
    short: 'Letting a source balance go below zero.',
    long: 'Normally a debit needs `balance − inflight_debit − queued debits ≥ amount`, otherwise you get `TXN_INSUFFICIENT_FUNDS`. `allow_overdraft: true` skips the check entirely. `overdraft_limit` (in major units) allows going negative down to that limit only.',
    example: '"allow_overdraft": true  or  "overdraft_limit": 500',
  },
  {
    id: 'atomic',
    term: 'Atomic',
    short: 'All or nothing: either every item in a batch succeeds, or none of them is kept.',
    long: 'In `POST /transactions/bulk`, `atomic: true` means that if one item fails, the items already applied are rolled back and the batch fails with `TXN_VALIDATION_ERROR`. Without it, each item stands on its own.',
    example: '{ "atomic": true, "transactions": [ … ] }',
  },
  {
    id: 'bulk',
    term: 'Bulk',
    short: 'Recording many transactions, or committing or voiding many holds, in one request.',
    long: '`POST /transactions/bulk` takes up to 10,000 transactions and returns a `bulk_` batch id. Top-level `skip_queue` / `inflight` apply to every item, and `run_async: true` answers 202 at once while the batch runs in the background. `POST /transactions/inflight/bulk/commit` and `/void` settle many holds and report success or failure per item.',
    example: '{ "atomic": true, "skip_queue": true, "transactions": [ { … }, { … } ] }',
  },
  {
    id: 'clearing-batch',
    term: 'Clearing batch (salary run)',
    short: 'A usage pattern for paying many people from one balance: debit the source once per chunk into `@clearing-<run>`, then fan out to the recipients with one bulk request.',
    long: 'The source is locked once per chunk instead of once per recipient, and the fan-out all starts from one clearing balance, so the queue can coalesce it. Every step has a reference (`payroll-<run>-chunk-<n>`, `payroll-<run>-chunk-<n>-emp-<i>`): re-sending the chunk debit replays it, and a re-sent fan-out item is refused as `TXN_DUPLICATE_REFERENCE`, so nobody is paid twice. When the run is done, `@clearing-<run>` is back at zero. No special endpoint is involved; see `docs/clearing-batch-pattern.md` and Postman folder 20.',
    example: '"source": "bln_employer", "destination": "@clearing-2026-12", "amount": 300  →  bulk: "@clearing-2026-12" → each employee',
  },
  {
    id: 'hot-balance',
    term: 'Hot balance (sharded)',
    short: 'A balance that takes thousands of postings at once, such as a fee pool or a merchant, because its amounts are split over 8, 16, 32 or 64 hidden shards.',
    long: 'Create it with `POST /balances` and `"hot": {"shard_count": 32}` (or `"hot": {}` for 32). A credit goes to shard `hash(transaction id) % shard_count`; a debit tries that shard, then the next one, and if neither holds enough it locks every shard in order and takes the money from all of them. So two postings to different shards never wait for each other. You never see the shards: every read (get, list, filter, history, snapshots) shows one total, and insufficient funds or an overdraft limit is checked against that total. `shard_count` is fixed once set; any other value is refused with 400 `BAL_VALIDATION_ERROR`. An existing balance can be made hot later with `POST /balances/{id}/shard` (admin role only, and only with nothing on hold). A background job, the rebalancer, keeps the shards level by moving money between them with internal transfers (reference `internal.rebalance.…`, from the balance to itself): the total never changes, and the transaction list hides them unless you filter with `reference_like=internal.rebalance.%`. See `docs/hot-balances.md` and Postman folder 21.',
    example: '{ "ledger_id": "ldg_…", "currency": "USD", "hot": { "shard_count": 32 } }',
  },
  {
    id: 'hot-lane',
    term: 'Hot lane (queue_lane)',
    short: 'A separate queue that a busy pair (one source, one destination, one currency) moves to while its transfers keep waiting for the same balance locks.',
    long: 'Off by default (`JBLINK_QUEUE_ENABLE_HOT_LANE`). A queued transfer normally waits in its source\'s partition queue. When one pair fails to get its locks 3 times within 5 minutes, its new transfers go to the hot lane instead, where one worker applies them in big batches. When the pair calms down and its backlog is done, it moves back. Jblink decides the lane when it accepts the transfer and saves it in `meta_data.queue_lane` as `normal` or `hot`; you cannot set it yourself (a value you send is dropped). The balances and the result are the same in either lane, only the speed differs. Not the same as a hot balance, which splits one balance into shards. See `docs/hot-accounts.md`.',
    example: '"meta_data": { "queue_lane": "normal" }',
  },
  {
    id: 'fx-paired-legs',
    term: 'FX paired legs',
    short: 'A usage pattern for currency conversion: two single-currency legs in one atomic bulk, through the position balances `@fx-USD` and `@fx-BDT`.',
    long: 'Jblink never converts currencies. Leg 1 moves USD from the customer into `@fx-USD`, leg 2 moves BDT out of `@fx-BDT` to the customer, and `atomic: true` means both apply or neither does. The rate and the other leg\'s reference go in each leg\'s `meta_data`. The `@fx-<CCY>` balances are the FX book: a positive balance is a long position in that currency, a negative one a short position. See `docs/fx-paired-legs.md` and Postman folder 20.',
    example: '{ "atomic": true, "transactions": [ { "source": "bln_cust_usd", "destination": "@fx-USD", "currency": "USD", … }, { "source": "@fx-BDT", "destination": "bln_cust_bdt", "currency": "BDT", … } ] }',
  },
  {
    id: 'distribution',
    term: 'Distribution (split)',
    short: 'Splitting one transfer across several destinations (or sources), each with a share.',
    long: 'Instead of `destination`, send `destinations: [{ identifier, distribution }]`. A distribution is a percentage (`"60%"`), a fixed amount (`"25.00"`), or `"left"` for the remainder (at most one). Each share becomes its own leg transaction. Shares that do not add up are `TXN_INVALID_DISTRIBUTION`.',
    example: '"destinations": [ { "identifier": "bln_bob", "distribution": "60%" }, { "identifier": "@cash", "distribution": "left" } ]',
  },
  {
    id: 'scheduled',
    term: 'Scheduled transaction',
    short: 'A transaction set to be applied at a future time.',
    long: 'Send `scheduled_for` as an RFC 3339 time. The transaction is stored with status SCHEDULED and moved to the queue when the time comes, where the worker applies it like any queued transfer.',
    example: '"scheduled_for": "2030-01-01T00:00:00Z"',
  },
  {
    id: 'effective-date',
    term: 'Effective date',
    short: 'The business date a transaction counts from, which can be earlier than when it was recorded (backdating).',
    long: 'Send `effective_date` (RFC 3339) to backdate. "Balance at a time" (`GET /balances/{id}/at`) counts transactions by their effective date, so a backdated transaction changes historic balances. It defaults to the time of recording.',
    example: '"effective_date": "2024-01-31T23:59:59Z"',
  },

  // ── Observation ────────────────────────────────────────────────────────────────────────
  {
    id: 'balance-history',
    term: 'Balance history',
    short: 'What a balance was at a past moment.',
    long: '`GET /balances/{id}/at?timestamp=…` returns credit, debit and net balance at that time. It starts from the latest snapshot before the time and replays transactions after it (by effective date). `from_source=true` replays from zero and ignores snapshots, which is slower but a good cross-check.',
    example: 'GET /balances/bln_…/at?timestamp=2024-01-01T00:00:00Z',
  },
  {
    id: 'snapshot',
    term: 'Snapshot',
    short: 'A stored copy of a balance\'s totals at a point in time, used to answer history queries quickly.',
    long: 'Snapshots are normally taken daily. `POST /balances-snapshots?batch_size=500` starts snapshotting all your balances in the background and answers 200 at once.',
  },
  {
    id: 'balance-monitor',
    term: 'Balance monitor',
    short: 'A threshold rule on one balance that notifies you when it holds, e.g. "balance > 5000".',
    long: 'A condition has a `field` (balance, credit_balance, debit_balance or an inflight_* total), an `operator` (`>`, `<`, `>=`, `<=`, `=`, `!=`), a `value` and a `precision`. The value is stored in minor units as `precise_value`. With trigger `edge` (the default) it fires once when the condition becomes true. With `level` it fires after every transaction while the condition stays true. Ids start with `mon_`.',
    example: '{ "balance_id": "bln_…", "condition": { "field": "balance", "operator": ">", "value": 5000, "precision": 100 }, "trigger": "edge" }',
  },
  {
    id: 'reconciliation',
    term: 'Reconciliation',
    short: 'Matching transactions reported by an outside party (e.g. your bank statement) against the ledger\'s transactions.',
    long: 'Upload a statement (`POST /reconciliation/upload`, CSV or JSON, or a public URL), then start a run with matching rules: `POST /reconciliation/start` with `upload_id`, `strategy` and `matching_rule_ids`. `POST /reconciliation/start-instant` takes the external transactions inline. The run reports matched and unmatched items. Ids start with `recon_`.',
  },
  {
    id: 'matching-rule',
    term: 'Matching rule',
    short: 'A set of criteria that decides when an external transaction and a ledger transaction are "the same".',
    long: 'Each criterion has a `field` (amount, date, description, reference, currency) and an `operator` (equals, greater_than, less_than, contains). An optional `allowable_drift` sets the tolerance: a fraction 0–1 for amount (0.01 = 1%), seconds for date, and a similarity percentage 0–100 for contains. Ids start with `rule_`.',
    example: '{ "name": "Amount + reference", "criteria": [ { "field": "amount", "operator": "equals", "allowable_drift": 0.01 }, { "field": "reference", "operator": "equals" } ] }',
  },

  // ── Data & querying ────────────────────────────────────────────────────────────────────
  {
    id: 'meta-data',
    term: 'meta_data',
    short: 'A free-form JSON object you can attach to ledgers, balances and transactions.',
    long: 'Use it for your own labels (`order_id`, `channel`, …). Never put personal data (PII: names, emails, phone numbers) in it: Jblink stores no personal data, and your product owns PII. It is returned as stored, can be filtered on (`meta_data.channel`), and can be merged later with `POST /{id}/metadata`, where new keys are added and existing keys are overwritten.',
    example: '"meta_data": { "channel": "web", "order_id": "42" }',
  },
  {
    id: 'filter',
    term: 'Filter',
    short: 'Searching a list with conditions, either as query parameters or as a POST /…/filter body.',
    long: 'Query style: `?status_eq=APPLIED&currency_eq=USD`. Body style: `{"filters": [{"field", "operator", "value"}], "logical_operator": "and", "sort_by", "sort_order", "include_count"}`. Operators are eq, ne, gt, gte, lt, lte, in (use `values`), between, like, ilike, isnull and isnotnull. An unknown field or operator is 400 `GEN_VALIDATION_ERROR`.',
    example: '{ "filters": [ { "field": "name", "operator": "ilike", "value": "%seed%" } ], "limit": 20, "include_count": true }',
  },
  {
    id: 'pagination',
    term: 'Pagination',
    short: 'Fetching a long list one page at a time with limit and offset.',
    long: '`limit` is how many rows to return (1–100; filter bodies default to 20) and `offset` is how many to skip. A non-numeric or out-of-range value is 400 `GEN_VALIDATION_ERROR`. Filter bodies can add `include_count: true` to also get the total number of matches.',
    example: 'GET /ledgers?limit=10&offset=20',
  },

  // ── Auth ───────────────────────────────────────────────────────────────────────────────
  {
    id: 'mtls',
    term: 'mTLS (mutual TLS)',
    short: 'A secure connection where the caller also shows a certificate, so the server knows exactly who is calling. It is the only way to call the Jblink ledger.',
    long: 'Normal HTTPS proves the server\'s identity to you. mTLS also proves yours to the server: your program presents a client certificate (a file signed by a certificate authority the server trusts) plus its private key. In Jblink, Envoy on `https://localhost:8443` checks the certificate against the dev CA in `dev-certs/ca.pem`. No certificate, or one the CA did not sign, and the connection is refused before the ledger sees anything. There are no API keys or passwords. Create the dev certificates with `scripts/dev-certs.sh` (run from the repo root). This console\'s server presents its own certificate for you, so you never paste anything.',
    example: 'curl --cert dev-certs/console.pem --key dev-certs/console-key.pem --cacert dev-certs/ca.pem https://localhost:8443/ledgers',
  },
  {
    id: 'spiffe-id',
    term: 'SPIFFE ID',
    short: 'The name written inside a client certificate that says which service is calling, e.g. `spiffe://jblink.local/console`.',
    long: 'SPIFFE is a standard way of naming services. Envoy reads the SPIFFE ID from the verified certificate and passes it to the ledger in the `X-Forwarded-Client-Cert` header; the ledger trusts that header only from Envoy. The ledger then looks the name up to decide its roles. This console is `spiffe://jblink.local/console`. Each file in `dev-certs/` is one identity: `<name>.pem` (certificate), `<name>-key.pem` (private key) and `<name>.p12` (both in one file for importing into a browser or Postman; password `changeit`).',
    example: 'spiffe://jblink.local/console',
  },
  {
    id: 'role',
    term: 'Role',
    short: 'What a caller is allowed to do. The ledger gives each SPIFFE ID a set of roles: poster, reader, admin, ops_recon.',
    long: '`poster` may move money (create transactions, holds, refunds, balances). `reader` may read and filter. `admin` may call `/admin/**` (hash-chain verification, self-reconciliation, exports) and do other operator actions such as creating ledgers and balance monitors or making a balance hot. `ops_recon` runs reconciliation (rules, uploads, matching). A caller whose roles do not cover a request gets 403 `AUTH_INSUFFICIENT_PERMISSIONS`. The console (`spiffe://jblink.local/console`) has all four.',
    example: 'spiffe://jblink.local/console → admin, poster, reader, ops_recon',
  },
  {
    id: 'envoy',
    term: 'Envoy',
    short: 'The small proxy in front of the ledger that checks every caller\'s client certificate (mTLS) and tells the ledger who is calling.',
    long: 'It listens on `https://localhost:8443` (`https://envoy:8443` inside docker compose). Its own server certificate is valid for the names `envoy` and `localhost`, so curl and browsers can verify it with `dev-certs/ca.pem`. After checking the caller\'s certificate it forwards the request to the ledger with the caller\'s SPIFFE ID in `X-Forwarded-Client-Cert`.',
  },
  {
    id: 'rate-limit',
    term: 'Rate limit',
    short: 'A cap on how many requests a caller may make per second.',
    long: 'A token bucket of `rps` requests per second with a `burst` allowance. Over the limit you get 429 `GEN_RATE_LIMITED` with a `Retry-After` header saying how many seconds to wait.',
  },

  // ── Integrity & ops ────────────────────────────────────────────────────────────────────
  {
    id: 'hash-chain',
    term: 'Hash chain',
    short: 'A tamper-evident chain where each transaction\'s hash includes the previous one, so editing history is detectable.',
    long: 'When enabled (`JBLINK_TRANSACTION_HASHCHAIN_ENABLED`), a worker seals every transaction in order into the ledger\'s SHA-256 chain (`chain_seq`, `head_hash`). `GET /admin/verify-chain` replays the chain from genesis and reports `verified` or the first broken sequence. With sealing off, chains stay empty (`last_seq: 0`) and verify trivially.',
    example: '{ "verified": true }',
  },
  {
    id: 'self-recon',
    term: 'Self-reconciliation',
    short: 'A daily check that recomputes every balance from its transactions and flags any stored balance that no longer matches ("drift").',
    long: 'Runs on the workers at `ledger.self-recon.cron` (default `0 30 0 * * *`, 00:30) in the ledger\'s business timezone (`JBLINK_TIMEZONE`, default UTC), once across all workers. A clean run writes `ledger.self_recon.completed` to the event feed; drift writes `ledger.self_recon.drift` with the balance ids and amounts and raises the metric `ledger.self_recon.drift`. `POST /admin/self-recon/run` runs it on demand.',
    example: '{ "clean": false, "drifts": [ { "balance_id": "bln_…", "fields": { "credit_balance": { "stored": "1255", "recomputed": "1250" } } } ] }',
  },
  {
    id: 'error-envelope',
    term: 'Error envelope',
    short: 'The JSON shape of every error; always branch on `error_detail.code`, never on the message.',
    long: 'Every error has `error_detail: {code, message, details}`. On top of that there are two shapes: standard `{"error": "<msg>", error_detail}`; and legacy validation `{"errors": {field: msg}, error_detail}` (transactions, ledgers, balances). A 500 `GEN_INTERNAL` always says just "internal server error".',
    example: '{ "error": "transaction not found", "error_detail": { "code": "TXN_NOT_FOUND", "message": "transaction not found", "details": null } }',
  },
  {
    id: 'http-status',
    term: 'HTTP status',
    short: 'The three-digit result code of a response: 2xx success, 4xx your request, 5xx the server.',
    long: 'In Jblink: 200 OK, 201 created, 202 accepted for background work, 204 done with no body. 400 bad input, 401 missing token (only `/metrics`), 403 your roles do not allow it, 404 not found, 409 conflict with existing state, 423 locked, 429 rate limited. 500 is a server error and 503 a dependency unavailable.',
  },
  {
    id: 'hold',
    term: 'Hold',
    short: 'Everyday name for an inflight transaction: money reserved now, settled (committed) or released (voided) later.',
    long: 'Create one with `POST /transactions` and `inflight: true`; settle it with `PUT /transactions/inflight/{id}` and `status` "commit" (optionally a partial `amount`) or "void". See the Holds page and the Holds tutorial.',
    example: '{ "amount": 200, "inflight": true, "source": "bln_alice…", "destination": "bln_bob…", … }',
  },
  {
    id: 'external-transaction',
    term: 'External transaction',
    short: 'A line from an outside statement (bank, payment provider) that reconciliation tries to match to a ledger transaction.',
    long: 'Send them in a CSV upload or inline to `POST /reconciliation/start-instant` as `external_transactions`. Each has an `id`, `amount`, `currency`, `reference`, `description`, `date` and `source`; matching rules decide which ledger transaction it pairs with.',
    example: '{ "id": "ext-1", "amount": 25.0, "currency": "USD", "reference": "pay-123", "date": "2026-01-16T00:00:00Z", "source": "bank" }',
  },
];

export const glossaryById = Object.fromEntries(GLOSSARY.map((t) => [t.id, t]));
