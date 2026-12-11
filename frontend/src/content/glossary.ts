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
    id: 'tenant',
    term: 'Tenant',
    short: 'One isolated customer of the Jblink platform; every record belongs to exactly one tenant.',
    long: 'Tenants never see each other\'s data, and the database enforces this with row-level security. A tenant is created by the platform admin (`POST /admin/tenants`), which returns its master key once. This console talks to the default tenant created at first start-up.',
    example: '{ "tenant_id": "tnt_01a2…", "name": "Acme", "status": "ACTIVE" }',
  },
  {
    id: 'ledger',
    term: 'Ledger',
    short: 'A named group of related balances within a tenant, e.g. "Customer wallets".',
    long: 'Every balance belongs to exactly one ledger. Ledgers have a name and optional `meta_data`, and names do not have to be unique. The special general ledger (`general_ledger_id`) always exists and holds system balances such as `@World`.',
    example: '{ "name": "Customer wallets", "meta_data": { "env": "local" } }',
  },
  {
    id: 'general-ledger',
    term: 'General ledger',
    short: 'The one built-in system ledger each tenant has, with the fixed id `general_ledger_id`.',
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
    long: 'Indicators are unique per tenant and currency, so `@cash` in USD and `@cash` in EUR are two balances. You can use an indicator anywhere a balance id is expected in `source` or `destination`. If it does not exist yet, Jblink creates it in the general ledger with the transaction\'s currency and precision.',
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
  {
    id: 'identity',
    term: 'Identity',
    short: 'A person or organisation that balances and accounts can belong to.',
    long: 'Identities hold contact and KYC-style fields (`first_name`, `email_address`, `dob`, `organization_name`, …) with `identity_type` `individual` or `organization`. Ids start with `idt_`. An identity that a balance or account still uses cannot be deleted (409 `GEN_CONFLICT`).',
    example: '{ "identity_type": "individual", "first_name": "Jane", "last_name": "Doe", "email_address": "jane@example.com", "dob": "1990-05-01" }',
  },
  {
    id: 'tokenization',
    term: 'Tokenization',
    short: 'Replacing a personal field (like email_address) with an encrypted token, which can be turned back into plain text later.',
    long: 'Call `POST /identities/{id}/tokenize/{field}` (mode `standard` or `format_preserving`) to tokenize, and `/detokenize` to read the plain text again. Detokenizing returns PII, so an API key needs `identities:write` even for the GET. It needs a key configured on the server. Without one, every tokenize call answers 403 `IDT_TOKENIZATION_DISABLED`, which is normal on a default local stack.',
  },
  {
    id: 'account',
    term: 'Account',
    short: 'An external bank-account record (bank name and number) linked to one balance.',
    long: 'An account is not another word for a balance: it describes where the money sits in the real world. Creating one either makes a new balance (`ledger_id` + `currency`) or reuses an existing `balance_id`. Ids start with `acc_`, and `GET /mocked-account` gives a random test account number.',
    example: '{ "ledger_id": "ldg_…", "identity_id": "idt_…", "currency": "USD", "bank_name": "Jblink Bank", "number": "0123456789" }',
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
    long: 'References are unique per tenant. Sending the same reference again with the same body replays the original (200, `Idempotent-Replayed: true`). With a different body it is refused with 409 `TXN_IDEMPOTENCY_MISMATCH`. Jblink derives some references itself: `<ref>_q` for a queued transfer\'s applied copy and `<id>_refund` for a refund.',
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
    long: 'The database records one entry per change of a ledger, balance or transaction `meta_data`. Read it with `GET /{ledgers|balances|transactions}/{id}/metadata/history`, oldest first, paged with `limit` (1–100, default 20) and `offset`. `changed_by` is the API key id, the JWT subject or `master_key`.',
    example: 'GET /balances/bln_123/metadata/history?limit=20&offset=0',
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

  // ── Fund lineage ───────────────────────────────────────────────────────────────────────
  {
    id: 'lineage',
    term: 'Fund lineage',
    short: 'Tracking which funding provider\'s money sits in a balance, e.g. "180.00 still from Stripe".',
    long: 'Create the balance with `track_fund_lineage: true` (this needs an `identity_id`). Credits name their provider in `meta_data.JBLINK_LINEAGE_PROVIDER`. Each debit is then allocated across the providers by the balance\'s allocation strategy. Read the results with `GET /balances/{id}/lineage` and `GET /transactions/{id}/lineage`.',
    example: '"meta_data": { "JBLINK_LINEAGE_PROVIDER": "stripe" }',
  },
  {
    id: 'allocation-strategy',
    term: 'Allocation strategy',
    short: 'How a debit from a lineage-tracked balance is split across its funding providers: FIFO, LIFO or PROPORTIONAL.',
    long: '`FIFO` (the default) spends the oldest provider\'s money first. `LIFO` spends the newest first. `PROPORTIONAL` takes from each provider in proportion to what it has left, and the rounding remainder goes to the last one. No provider is ever drawn below zero.',
    example: '{ "track_fund_lineage": true, "allocation_strategy": "FIFO", "identity_id": "idt_…", … }',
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
    id: 'hook',
    term: 'Hook',
    short: 'An HTTP callback you register that Jblink calls before or after each transaction.',
    long: '`type` is `PRE_TRANSACTION` or `POST_TRANSACTION`, with an absolute public `url`, a `timeout` in seconds and a `retry_count`. Hook calls are queued and do not block or veto the transaction. Hook endpoints need the master key or an API key with `hooks:*`. Ids start with `hook_`.',
    example: '{ "name": "fraud-check", "url": "https://example.com/hooks/pre", "type": "PRE_TRANSACTION", "active": true, "timeout": 10, "retry_count": 3 }',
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
  {
    id: 'search',
    term: 'Search',
    short: 'Full-text search over ledgers, balances, transactions and more, powered by Typesense.',
    long: '`POST /search/{collection}` takes `q` and `query_by` (required). `POST /multi-search` runs several searches at once. Search is optional: it runs only with `docker compose --profile search`, and without it the endpoints answer 503 `SRCH_FAILED`. `POST /search/reindex` rebuilds the index from the database.',
    example: '{ "q": "seed", "query_by": "reference,description", "per_page": 5 }',
  },

  // ── Data & querying ────────────────────────────────────────────────────────────────────
  {
    id: 'meta-data',
    term: 'meta_data',
    short: 'A free-form JSON object you can attach to ledgers, balances, transactions and identities.',
    long: 'Use it for your own labels (`order_id`, `channel`, …). It is returned as stored, can be filtered on (`meta_data.channel`), and can be merged later with `POST /{id}/metadata`, where new keys are added and existing keys are overwritten. A few `JBLINK_*` keys have meaning, e.g. `JBLINK_LINEAGE_PROVIDER`.',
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
    id: 'master-key',
    term: 'Master key',
    short: 'The tenant\'s all-powerful key, sent as `X-Jblink-Key`; it may call every tenant endpoint.',
    long: 'Its format is `mk_<tenant_id>_<secret>`. It is shown only once, when the tenant is created or its key is rotated (`POST /admin/tenants/{id}/rotate-master-key`). Scopes do not limit it, but it cannot call platform routes such as /admin or /backup (403).',
    example: 'X-Jblink-Key: mk_tnt_01a2…_s3cr3t',
  },
  {
    id: 'api-key',
    term: 'API key',
    short: 'A limited key you create for one owner, with a fixed list of scopes and an expiry date.',
    long: 'Create one with `POST /api-keys` (`name`, `owner`, `scopes`, `expires_at`). The plaintext key is returned once only, and listings never show it again. Send it as `X-Jblink-Key`. A revoked or unknown key is 401 `AUTH_INVALID_API_KEY`, and an expired one 401 `AUTH_EXPIRED_API_KEY`. A key can never grant scopes broader than its own.',
    example: '{ "name": "reader", "owner": "seed-user", "scopes": ["ledgers:read", "balances:read"], "expires_at": "2030-01-01T00:00:00Z" }',
  },
  {
    id: 'scope',
    term: 'Scope',
    short: 'One permission of an API key, written `resource:action`, e.g. `transactions:write`.',
    long: 'Resources: ledgers, balances, accounts, identities, transactions, balance-monitors, hooks, api-keys, search, reconciliation, metadata, backup. Actions: read (GET), write (POST/PUT/PATCH), delete (DELETE). `*` is a wildcard for either part (`*:*` = everything). POST …/filter and multi-search only need read. Detokenizing needs `identities:write`, and hooks need `hooks:*`.',
    example: '["ledgers:read", "transactions:*"]',
  },
  {
    id: 'platform-key',
    term: 'Platform key',
    short: 'The operator\'s key for the platform admin API, sent as `X-Platform-Key`.',
    long: 'It manages tenants (`/admin/tenants`: create, list, suspend, rotate master key), verifies hash chains (`/admin/verify-chain`) and runs backups (`/backup`, `/backup-s3`). It belongs to no tenant, so tenant routes such as /ledgers answer 401 `AUTH_MISSING_PRINCIPAL` with it.',
    example: 'X-Platform-Key: <platform secret>',
  },
  {
    id: 'rate-limit',
    term: 'Rate limit',
    short: 'A cap on how many requests a caller may make per second.',
    long: 'Each credential (master key, API key) has its own token bucket of `rps` requests per second with a `burst` allowance. A tenant sets it in `settings.rate_limit`, and the server default is unlimited. Over the limit you get 429 `GEN_RATE_LIMITED` with `Retry-After`. Separately, an address that gets many 401s (20 per minute by default) is throttled.',
    example: '"settings": { "rate_limit": { "rps": 50, "burst": 100 } }',
  },

  // ── Integrity & ops ────────────────────────────────────────────────────────────────────
  {
    id: 'hash-chain',
    term: 'Hash chain',
    short: 'A tamper-evident chain where each transaction\'s hash includes the previous one, so editing history is detectable.',
    long: 'When enabled (`JBLINK_TRANSACTION_HASHCHAIN_ENABLED`), a worker seals every transaction in order into its tenant\'s SHA-256 chain (`chain_seq`, `head_hash`). `GET /admin/verify-chain` replays each chain from genesis and reports `verified` or the first broken sequence. With sealing off, chains stay empty (`last_seq: 0`) and verify trivially.',
    example: '{ "verified": true, "tenants": [ { "tenant_id": "tnt_…", "verified": true, "last_seq": 0, "broken_seq": null } ] }',
  },
  {
    id: 'backup',
    term: 'Backup',
    short: 'A database dump the platform admin can trigger, to local disk or to S3-compatible storage.',
    long: '`GET /backup` writes a pg_dump to disk, and `GET /backup-s3` uploads it (MinIO locally). Both need the platform key, and a failure is 500 `ADMIN_BACKUP_FAILED` in the nested error envelope.',
  },
  {
    id: 'error-envelope',
    term: 'Error envelope',
    short: 'The JSON shape of every error; always branch on `error_detail.code`, never on the message.',
    long: 'Every error has `error_detail: {code, message, details}`. On top of that there are four shapes: standard `{"error": "<msg>", error_detail}`; legacy validation `{"errors": {field: msg}, error_detail}` (transactions, ledgers, balances, accounts); bare `{code, message, details, error_detail}` (hooks); and nested `{"error": {code, message, details}, error_detail}` (backups). A 500 `GEN_INTERNAL` always says just "internal server error".',
    example: '{ "error": "transaction not found", "error_detail": { "code": "TXN_NOT_FOUND", "message": "transaction not found", "details": null } }',
  },
  {
    id: 'http-status',
    term: 'HTTP status',
    short: 'The three-digit result code of a response: 2xx success, 4xx your request, 5xx the server.',
    long: 'In Jblink: 200 OK, 201 created, 202 accepted for background work, 204 done with no body. 400 bad input, 401 no or bad credential, 403 not allowed, 404 not found, 409 conflict with existing state, 423 locked, 429 rate limited. 500 is a server error and 503 a dependency unavailable.',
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
