/**
 * Plain-English "why" for catalog scenarios, keyed by the exact Postman request name
 * (see src/scenarios/catalog.generated.json → folders[].requests[].name).
 * One or two sentences a junior developer understands: what the request tries and why the
 * backend answers the way it does. Scenarios without an entry fall back to the error-code hint.
 *
 * Note: names are not unique across folders ("NEG 400 GEN_VALIDATION_ERROR filter on unknown
 * field" is used by ledgers, identities, balances, transactions and accounts), so that entry is
 * written to fit all of them.
 */
export const SCENARIO_WHY: Record<string, string> = {
  // ── 00 Health & public ───────────────────────────────────────────────────────────────────
  Root: 'The simplest possible call: GET / needs no credential and answers "server running...". If this fails, the backend is not up at all.',
  Health:
    'GET /health is public and reports whether the backend and its dependencies (database, Redis) are UP. Check it first whenever anything else looks broken.',
  Readiness:
    'The Spring readiness probe tells a load balancer whether this instance is ready to take traffic. It is public and should say UP once start-up has finished.',
  'OpenAPI document':
    'GET /v3/api-docs is the machine-readable OpenAPI 3.1 description of every route. The test checks that the core paths (/ledgers, /balances, /transactions, /identities) are documented.',
  'Metrics (bearer token)':
    '/metrics serves Prometheus counters and is protected by its own bearer token, not by tenant keys. With the "Metrics bearer token" credential it answers 200 with plain-text metrics.',
  'NEG 401 AUTH_MISSING_API_KEY no credential':
    'Every tenant route needs an X-Jblink-Key header. With no credential at all, /ledgers is refused with 401 AUTH_MISSING_API_KEY before any data is read.',
  'NEG 401 AUTH_METRICS_TOKEN_REQUIRED metrics without bearer token':
    '/metrics checks only for its bearer token. Sending nothing gets 401 AUTH_METRICS_TOKEN_REQUIRED, which shows the metrics are not public.',

  // ── 01 Bootstrap ─────────────────────────────────────────────────────────────────────────
  'Find default tenant':
    'Uses the platform key to list tenants and find the default one created at first start-up from JBLINK_SERVER_SECRET_KEY. Its id is what the tenant master key is built from.',
  'Master key works':
    'A first tenant call with the master key. A 200 with an array proves the key is accepted and the tenant is bound.',
  'NEG 404 GEN_NOT_FOUND unknown route':
    'No controller handles /no-such-route, so the backend answers 404 GEN_NOT_FOUND in the standard error envelope instead of an HTML error page.',
  'NEG 400 GEN_VALIDATION_ERROR non-numeric limit':
    'limit must be a whole number between 1 and 100. "abc" cannot be parsed, so the list is refused with 400 GEN_VALIDATION_ERROR "Invalid limit value".',

  // ── 02 Ledgers ───────────────────────────────────────────────────────────────────────────
  'Create ledger':
    'Creates a ledger, a named group for balances. The 201 response has a new ldg_ id, echoes name and meta_data, and stamps created_at in RFC 3339.',
  'Get ledger': 'Reads the ledger back by its ldg_ id to prove it was stored with its name and meta_data.',
  'Rename ledger':
    'PUT replaces the ledger name. The id stays the same, and only the name changes.',
  'List ledgers':
    'Lists ledgers page by page with limit and offset. The test checks that no more than limit rows come back and that each row is a ledger.',
  'Filter ledgers':
    'POST /ledgers/filter searches with conditions. Here ilike "%{{run}}%" finds exactly the ledger created in this run, and include_count adds the total.',
  'NEG 400 GEN_VALIDATION_ERROR create ledger without name':
    'name is the only required ledger field. A body with only meta_data is refused with 400 GEN_VALIDATION_ERROR, and nothing is created.',
  'NEG 400 GEN_MALFORMED_REQUEST create ledger with malformed JSON':
    'The body {"name": is cut off, so it is not JSON at all. The backend cannot even read it and answers 400 GEN_MALFORMED_REQUEST, which is different from a validation error.',
  'NEG 404 LGR_NOT_FOUND get unknown ledger':
    'The ldg_ id is random and was never created, so the lookup answers 404 LGR_NOT_FOUND.',
  'NEG 404 LGR_NOT_FOUND rename unknown ledger':
    'You cannot rename what does not exist. The PUT is refused with 404 LGR_NOT_FOUND, and the backend does not create a ledger on the fly.',
  'NEG 400 GEN_VALIDATION_ERROR rename to blank name':
    'A ledger must always have a name, so renaming it to "" is refused with 400 GEN_VALIDATION_ERROR and the old name is kept.',
  'NEG 400 GEN_VALIDATION_ERROR filter on unknown field':
    'Filters may only use the columns that the resource exposes. "no_such_field" is not one of them, so the filter is refused with 400 GEN_VALIDATION_ERROR rather than silently matching nothing.',
  'NEG 400 GEN_VALIDATION_ERROR filter with unknown operator':
    'Operators must be one of eq, ne, gt, gte, lt, lte, in, between, like, ilike, isnull or isnotnull. "bogus" is not, so the request is refused with 400 GEN_VALIDATION_ERROR.',

  // ── 03 Identities ────────────────────────────────────────────────────────────────────────
  'Create identity':
    'Creates an individual (Jane Doe) with contact details and meta_data. The 201 has an idt_ id, and dob comes back as an RFC 3339 timestamp.',
  'Create identity (organization)':
    'Identities can also be organisations: identity_type "organization" with organization_name and category. A later scenario uses it as the owner of an account.',
  'Get identity': 'Reads Jane back by id to prove the fields were stored.',
  'Update identity':
    'PUT changes just the phone number. Fields you leave out keep their values, and the response is a short message.',
  'List identities': 'Lists identities with a limit and returns an array of identity objects.',
  'Filter identities':
    'Filters identities on first_name = Jane with limit 5. The test checks that every row matches and that the limit is honoured.',
  'Tokenized fields':
    'Shows which personal fields of this identity are currently stored as tokens. On a fresh identity the tokenized_fields array is empty.',
  'Tokenize one field':
    'Tries to replace email_address with a format-preserving token. On the default local stack no tokenization key is configured, so 403 IDT_TOKENIZATION_DISABLED is an accepted answer here.',
  'Tokenize fields':
    'Same as above for a list of fields (first_name) in standard mode. It answers 200 if tokenization is configured, else 403 IDT_TOKENIZATION_DISABLED.',
  'Detokenize one field':
    'Asks for the plain text of email_address. If the earlier tokenize calls were refused, the field was never tokenized and the answer is 400 IDT_FIELD_NOT_TOKENIZED. Otherwise the original email comes back.',
  'Detokenize all':
    'With an empty fields list, every tokenized field is detokenized. It returns a fields object, which is empty when nothing was tokenized.',
  'NEG 404 IDT_NOT_FOUND get unknown identity': 'The idt_ id was never created, so the read answers 404 IDT_NOT_FOUND.',
  'NEG 404 IDT_NOT_FOUND update unknown identity':
    'Updating needs an existing identity. A random idt_ id gets 404 IDT_NOT_FOUND, and nothing is created.',
  'NEG 404 IDT_NOT_FOUND tokenized fields of unknown identity':
    'Tokenization endpoints first look the identity up. An unknown id is 404 IDT_NOT_FOUND.',
  'NEG 400 IDT_FIELD_NOT_TOKENIZABLE tokenize unknown field':
    'Only known personal fields can be tokenized. "no_such_field" is checked before the tokenization key, so you get 400 IDT_FIELD_NOT_TOKENIZABLE even when tokenization is disabled.',
  'NEG 400 GEN_VALIDATION_ERROR tokenize with no fields':
    'Tokenizing "no fields" makes no sense, so an empty fields list is refused with 400 GEN_VALIDATION_ERROR "at least one field must be specified".',
  'NEG 404 IDT_NOT_FOUND detokenize field of unknown identity':
    'The identity does not exist, so there is nothing to detokenize: 404 IDT_NOT_FOUND.',
  'NEG 404 IDT_NOT_FOUND detokenize unknown identity':
    'Same rule for the bulk detokenize route. An unknown idt_ id answers 404 IDT_NOT_FOUND.',

  // ── 04 Balances ──────────────────────────────────────────────────────────────────────────
  'Create balance: Alice USD':
    'Creates an empty USD balance with precision 100 (cents) in the seed ledger. It starts at zero: money only arrives through transactions.',
  'Create balance: Bob USD': 'A second USD balance (Bob), so the scenarios can move money between two wallets.',
  'Create balance: lineage-tracked':
    'A balance with track_fund_lineage and allocation_strategy FIFO, linked to Jane. Lineage needs an identity_id, and FIFO means the oldest provider\'s money is spent first.',
  'Create balance: @cash_{{run}} (general ledger)':
    'Indicator balances (@name) may only live in the general ledger, so ledger_id is general_ledger_id. Afterwards the balance can be used as "@cash_…" instead of its bln_ id.',
  'Get balance (include ledger, with queued)':
    'include=ledger embeds the parent ledger in the response, and with_queued=true adds the totals of queued (not yet applied) transactions.',
  'Get balance by indicator':
    'Looks a balance up by indicator and currency instead of id. It returns the same @cash balance created above.',
  'Link balance to identity':
    'Attaches Alice\'s balance to the Jane identity. The balance itself does not change, only its identity_id.',
  'List balances':
    'Lists balances with a query-string filter (ledger_id_eq=…). Every returned row belongs to the seed ledger.',
  'Filter balances':
    'The same idea as a POST filter body with sorting. Exactly the 3 balances created in the seed ledger come back, oldest first.',
  'NEG 400 BAL_VALIDATION_ERROR create balance without ledger_id':
    'Every balance must belong to a ledger. Without ledger_id the request fails with 400 BAL_VALIDATION_ERROR, using the legacy {"errors": {...}} envelope.',
  'NEG 400 GEN_BAD_REQUEST create balance in unknown ledger':
    'The body is complete, but the ledger_id does not exist in your tenant. That is reported as 400 GEN_BAD_REQUEST "Invalid ledger ID", not a 404, because the bad id is inside the body.',
  'NEG 404 BAL_NOT_FOUND get unknown balance': 'A random bln_ id was never created, so the lookup answers 404 BAL_NOT_FOUND.',
  'NEG 404 BAL_NOT_FOUND unknown indicator':
    'No balance named @no_such_… exists in USD. A plain GET never creates indicators (only transactions do), so the answer is 404 BAL_NOT_FOUND.',
  'NEG 404 IDT_NOT_FOUND link balance to unknown identity':
    'The balance exists, but the identity does not. The link is refused with 404 IDT_NOT_FOUND.',
  'NEG 404 BAL_NOT_FOUND link unknown balance to identity':
    'This time the identity is real but the balance is not, so the answer is 404 BAL_NOT_FOUND.',
  'NEG 400 GEN_VALIDATION_ERROR filter limit out of range':
    'A filter page may hold at most 100 rows. limit 1000 is refused with 400 GEN_VALIDATION_ERROR instead of being silently capped.',

  // ── 05 Transactions ──────────────────────────────────────────────────────────────────────
  'Fund Alice from @World (sync)':
    'Brings $1000 into the system: @World (the outside world) pays Alice. allow_overdraft lets @World go negative, and skip_queue applies it at once, so the 201 already says APPLIED with precise_amount 100000.',
  'Replay same request (idempotent)':
    'Same reference + same body = the backend recognises a retry and returns the original transaction (200, Idempotent-Replayed: true) instead of moving money twice.',
  'Transfer Alice -> Bob (queued)':
    'Without skip_queue the transfer is only accepted (201, status QUEUED). A background worker applies it moments later.',
  'Poll queued copy <ref>_q':
    'The worker records the outcome of a queued transfer as a copy with reference <ref>_q. 404 means "not processed yet", so the runner polls until it is APPLIED and points back to the queued parent.',
  'Dry run (preview only)':
    'dry_run: true asks "what would happen?". It answers 200 with the would-be result and Alice\'s balance minus 5000 minor units, but nothing is saved and the reference stays unused.',
  'Split: Alice -> Bob 60% / @cash rest':
    'One payment split across destinations: Bob gets 60% and @cash gets the "left" remainder. Each share becomes its own leg transaction that echoes its distribution.',
  'NEG 400 TXN_INSUFFICIENT_FUNDS overdraft is rejected (sync)':
    'Bob does not have $999,999 and overdraft is not allowed. Because skip_queue applies it now, the funds check fails in the request itself with 400 TXN_INSUFFICIENT_FUNDS.',
  'Scheduled transaction':
    'scheduled_for in the future stores the transaction as SCHEDULED. It is moved to the queue and applied only when that time arrives (2030 here).',
  'NEG 400 TXN_INVALID_AMOUNT empty body':
    'An empty body breaks many rules at once (amount, currency, reference, source…). The most specific one wins: the amount is missing, so the code is TXN_INVALID_AMOUNT and the "errors" map lists every field.',
  'NEG 400 TXN_INVALID_AMOUNT negative amount':
    'Money moves from source to destination, so amounts must be positive. -5 is refused with 400 TXN_INVALID_AMOUNT "amount cannot be negative".',
  'NEG 400 TXN_VALIDATION_ERROR missing reference':
    'Every transaction needs a reference: it is the idempotency key that makes retries safe. Without one the request fails with 400 TXN_VALIDATION_ERROR (reference: cannot be blank).',
  'NEG 400 TXN_VALIDATION_ERROR currency mismatch with balance':
    'Alice\'s balance holds USD, and there is no currency conversion. A EUR transaction into it is refused with 400 TXN_VALIDATION_ERROR "currency mismatch".',
  'NEG 409 TXN_IDEMPOTENCY_MISMATCH reused reference with a different body':
    'The reference "seed-fund-…" was already used with amount 1000; reusing it with 2000 is ambiguous, so the backend refuses rather than guessing.',
  'NEG 400 GEN_MALFORMED_REQUEST malformed JSON':
    'The body {"amount": 1, is not valid JSON, so it fails before any transaction rule is checked: 400 GEN_MALFORMED_REQUEST.',

  // ── 06 Transaction queries ───────────────────────────────────────────────────────────────
  'Get by id': 'Reads the funding transaction by its txn_ id and confirms it is APPLIED.',
  'Get by reference':
    'Looks the same transaction up by your own reference instead of the txn_ id, which is handy when you only know your order number.',
  'List (query filters)':
    'Query-string filters status_eq=APPLIED and currency_eq=USD. Every row matches, and at most 10 are returned.',
  'Filter by balance':
    'balance_id is a special filter meaning "source or destination". Combined with status in [APPLIED, INFLIGHT] and newest-first sorting, it returns Alice\'s activity.',
  'Filter by metadata':
    'Filters can reach inside meta_data with dot notation. meta_data.channel = seed finds the transactions tagged by this run.',
  'Recover stuck queued rows':
    'Re-queues QUEUED transactions older than the threshold (5m) that never got a worker result, for example after a crash. It echoes the threshold as "5m0s" and how many rows were recovered.',
  'NEG 404 TXN_NOT_FOUND get unknown transaction': 'A random txn_ id does not exist, so the answer is 404 TXN_NOT_FOUND.',
  'NEG 404 TXN_NOT_FOUND unknown reference':
    'No transaction was ever recorded with this reference, so the lookup answers 404 TXN_NOT_FOUND.',
  'NEG 400 GEN_VALIDATION_ERROR recover with unparseable threshold':
    'threshold must be a duration such as 5m or 1h. "banana" cannot be parsed, so recovery is refused with 400 GEN_VALIDATION_ERROR.',

  // ── 07 Inflight (holds) ──────────────────────────────────────────────────────────────────
  'Create hold 1 (200.00)':
    'inflight: true reserves $200 from Alice for Bob without settling it, like a card authorisation. Status is INFLIGHT, and the money sits in the inflight totals.',
  'Partial commit 50.00':
    'Settles only $50 of the $200 hold. This creates an APPLIED child transaction of 5000 minor units, and $150 stays reserved.',
  'Void the remainder':
    'Releases what is left of hold 1 (15000 minor units) back to Alice. The hold is finished and records a VOID.',
  'Create hold 2 (30.00)': 'Another hold, used to show bulk commit.',
  'Create hold 3 (20.00)': 'Another hold, used to show bulk void.',
  'Bulk commit':
    'Commits several holds in one call (here just hold 2). The response counts successes and failures item by item.',
  'Bulk void': 'Voids several holds by id in one call (here hold 3), with a per-item result.',
  'NEG 400 TXN_INVALID_STATUS_ACTION unsupported status action':
    'A hold can only be committed or voided. "refund" is not a hold action (refunds have their own endpoint), so it is refused with 400 TXN_INVALID_STATUS_ACTION.',
  'NEG 404 TXN_NOT_FOUND commit unknown hold': 'There is no transaction with this id to commit, so the answer is 404 TXN_NOT_FOUND.',
  'NEG 409 TXN_ALREADY_VOIDED commit a voided hold':
    'Hold 1 was voided above, so its reservation is gone. Committing it now would move money that is no longer held, so it is refused with 409 TXN_ALREADY_VOIDED.',
  'NEG 400 TXN_BULK_EMPTY bulk commit with no transactions':
    'An empty transactions list means there is nothing to commit, so the request is refused with 400 TXN_BULK_EMPTY.',
  'NEG 400 TXN_BULK_EMPTY bulk void with no ids': 'Same rule for bulk void: an empty transaction_ids list is 400 TXN_BULK_EMPTY.',
  'Bulk commit unknown hold reports a per-item failure':
    'Bulk calls do not fail as a whole because one item is bad. The request answers 200 with succeeded 0 and failed 1, and that item\'s status is "failed".',

  // ── 08 Bulk, refunds ─────────────────────────────────────────────────────────────────────
  'Bulk (atomic, sync)':
    'Records two transactions in one request with atomic: true (all or nothing) and skip_queue (applied now). Both come back applied under one bulk_ batch id.',
  'Bulk (async)':
    'run_async: true answers 202 at once with a bulk_ id and status processing. The batch then runs in the background.',
  'Refundable payment @World -> Bob': 'An APPLIED $25 payment that the next scenario will refund.',
  'Refund it':
    'POST /refund-transaction/{id} creates a new transaction that swaps source and destination, so Bob pays the $25 back. Its reference is <id>_refund, and the original stays unchanged.',
  'NEG 409 TXN_ALREADY_REFUNDED refund again is refused':
    'A transaction can be refunded only once; a second refund would pay the money back twice, so it is refused with 409 TXN_ALREADY_REFUNDED.',
  'NEG 400 TXN_BULK_EMPTY bulk with no transactions': 'A bulk request with an empty transactions list has nothing to record: 400 TXN_BULK_EMPTY.',
  'NEG 404 TXN_NOT_FOUND refund unknown transaction': 'You can only refund a transaction that exists, so a random id is 404 TXN_NOT_FOUND.',

  // ── 09 Fund lineage ──────────────────────────────────────────────────────────────────────
  'Credit lineage balance (provider stripe)':
    'Funds the lineage-tracked balance with $300 and tags the money\'s origin with meta_data.JBLINK_LINEAGE_PROVIDER = "stripe".',
  'Debit lineage balance':
    'Spends $120 from the lineage balance. Jblink records which provider that money came from (stripe, by FIFO).',
  'Balance lineage':
    'Shows per provider how much came in, how much was spent and what is left: stripe 30000 in, 12000 spent, 18000 remaining (minor units).',
  'Transaction lineage': 'For the $120 debit, shows how it was allocated across providers: all of it to stripe.',
  'NEG 404 BAL_NOT_FOUND lineage of unknown balance': 'Lineage is read from a balance, and this one does not exist: 404 BAL_NOT_FOUND.',
  'NEG 404 TXN_NOT_FOUND lineage of unknown transaction': 'No such transaction exists, so there is no allocation to show: 404 TXN_NOT_FOUND.',

  // ── 10 Balance history & snapshots ───────────────────────────────────────────────────────
  'Balance now':
    'Reads Alice\'s current balance. The test checks the core ledger rule: balance = credit_balance − debit_balance.',
  'Balance at timestamp':
    'Asks what Alice\'s balance was at a given moment. It starts from the latest snapshot before then and replays later transactions by effective date.',
  'Balance at timestamp (from source)':
    'from_source=true ignores snapshots and replays every transaction from zero. It is slower but a good cross-check that snapshots are right.',
  'Trigger snapshots':
    'Starts taking snapshots of all your balances in the background, 500 per batch. It answers 200 right away with a "Snapshotting…" message.',
  'NEG 400 BAL_INVALID_TIMESTAMP non-ISO timestamp':
    '"yesterday" is not a point in time the backend can parse. Timestamps must be RFC 3339 like 2024-01-01T15:04:05Z, so the answer is 400 BAL_INVALID_TIMESTAMP.',
  'NEG 404 BAL_NOT_FOUND history of unknown balance': 'History needs an existing balance, and this bln_ id is unknown: 404 BAL_NOT_FOUND.',
  'NEG 400 GEN_VALIDATION_ERROR snapshots with negative batch_size':
    'A batch must hold at least one balance, so batch_size=-1 is refused with 400 GEN_VALIDATION_ERROR.',

  // ── 11 Balance monitors ──────────────────────────────────────────────────────────────────
  'Create monitor':
    'Watches Alice: notify when balance > 5000.00. The value is stored exactly as precise_value 500000 (value × precision), and trigger "edge" fires once when the condition becomes true.',
  'Get monitor': 'Reads the monitor back by its mon_ id.',
  'List monitors': 'Lists all monitors of the tenant, including the one just created.',
  'Monitors for balance': 'Lists only the monitors attached to Alice\'s balance.',
  'Update monitor':
    'Changes the threshold to 2500 and the description. Fields you leave out keep their values.',
  'NEG 400 GEN_VALIDATION_ERROR create monitor with empty body':
    'A monitor needs at least a balance_id and a condition. An empty body is refused with 400 GEN_VALIDATION_ERROR.',
  'NEG 400 GEN_VALIDATION_ERROR create monitor with unknown operator':
    'Conditions support only >, <, >=, <=, = and !=. "~" is unknown, so the monitor is refused with 400 GEN_VALIDATION_ERROR.',
  'NEG 404 BAL_MONITOR_NOT_FOUND get unknown monitor': 'The mon_ id was never created, so the answer is 404 BAL_MONITOR_NOT_FOUND.',
  'NEG 404 BAL_MONITOR_NOT_FOUND update unknown monitor': 'You cannot update a monitor that does not exist: 404 BAL_MONITOR_NOT_FOUND.',
  'Monitors for unknown balance is empty':
    'Listing monitors by balance is a search, not a lookup. An unknown balance simply has no monitors, so the answer is 200 with an empty array rather than a 404.',

  // ── 12 Accounts ──────────────────────────────────────────────────────────────────────────
  'Mocked account number':
    'Generates a random 10-digit bank account number for testing. Nothing is stored.',
  'Create account (new balance)':
    'Creates a bank-account record for Jane in the seed ledger. Because no balance_id is given, Jblink creates a new USD balance for it.',
  'Create account (existing balance)':
    'Creates an account owned by the organisation identity but reuses Bob\'s existing balance (balance_id) instead of making a new one.',
  'Get account (include all)':
    'include=balance,identity,ledger embeds the related records in one response, so you do not need three extra calls.',
  'List accounts': 'Lists accounts with a limit of 10.',
  'Filter accounts': 'Filters accounts by ledger_id. Every row belongs to the seed ledger.',
  'NEG 400 GEN_VALIDATION_ERROR create account with empty body':
    'An account needs either an existing balance_id or a ledger_id plus currency to create one. An empty body has neither, so it is refused with 400 GEN_VALIDATION_ERROR.',
  'NEG 404 IDT_NOT_FOUND create account for unknown identity':
    'The account would belong to an identity that does not exist, so creation is refused with 404 IDT_NOT_FOUND.',
  'NEG 404 ACC_NOT_FOUND get unknown account': 'The acc_ id was never created, so the answer is 404 ACC_NOT_FOUND.',

  // ── 13 Metadata ──────────────────────────────────────────────────────────────────────────
  'Merge metadata on balance':
    'POST /{id}/metadata merges keys into the existing meta_data. tier and kyc are added, and earlier keys such as owner are kept.',
  'Merge metadata on transaction':
    'Transactions are immutable, but their meta_data may still be enriched later. Here a "note" key is added.',
  'Merge metadata on ledger': 'The same merge endpoint works for ledgers (ldg_ ids).',
  'Merge metadata on identity': 'The same merge endpoint works for identities (idt_ ids).',
  'NEG 404 META_ENTITY_NOT_FOUND metadata on unknown balance':
    'The id looks like a balance (bln_) but no such balance exists, so the answer is 404 META_ENTITY_NOT_FOUND.',
  'NEG 400 META_UNSUPPORTED_ENTITY metadata on unsupported id prefix':
    'The endpoint picks the entity type from the id prefix, and only txn_, ldg_, bln_ and idt_ support metadata. "zzz_" is refused with 400 META_UNSUPPORTED_ENTITY.',
  'NEG 400 GEN_MALFORMED_REQUEST metadata without meta_data':
    'The body must contain a meta_data object to merge. An empty body has nothing to merge, which this endpoint reports as 400 GEN_MALFORMED_REQUEST.',

  // ── 14 API keys & scopes ─────────────────────────────────────────────────────────────────
  'NEG 401 AUTH_INVALID_API_KEY wrong master key':
    'The key has the right shape but the wrong secret. Authentication fails with 401 AUTH_INVALID_API_KEY, and the response does not say which part was wrong.',
  'NEG 401 AUTH_MISSING_API_KEY list balances without credential':
    'Reading balances needs a credential like every tenant route. With none, the answer is 401 AUTH_MISSING_API_KEY.',
  'NEG 401 AUTH_MISSING_API_KEY record without credential':
    'Moving money without a credential is refused with 401 AUTH_MISSING_API_KEY before the body is even looked at.',
  'Create read-only key':
    'The master key creates an API key for owner seed-user with only ledgers:read and balances:read. The plaintext key is shown once in this response and never again.',
  'Read with key: allowed':
    'GET /ledgers needs ledgers:read, which the new key has, so it is allowed (200).',
  'NEG 403 AUTH_INSUFFICIENT_PERMISSIONS read-only key cannot write':
    'POST /ledgers needs ledgers:write and the key only has ledgers:read. The key is valid (not 401) but not allowed, so the answer is 403 AUTH_INSUFFICIENT_PERMISSIONS.',
  'NEG 403 AUTH_INSUFFICIENT_PERMISSIONS key without api-keys scope cannot mint keys':
    'Creating keys needs api-keys:write, which this key lacks, so it is stopped with 403 AUTH_INSUFFICIENT_PERMISSIONS before the *:* escalation is even considered.',
  'List keys for owner':
    'Lists seed-user\'s keys. Listings never include the plaintext key, only its metadata (name, scopes, expiry, revoked).',
  'NEG 400 GEN_VALIDATION_ERROR create key with empty body':
    'A key needs at least name, scopes and expires_at. An empty body is refused with 400 GEN_VALIDATION_ERROR.',
  'NEG 400 APIKEY_INVALID create key with unknown scope':
    'Scopes must be resource:action with a known resource. "nope" is not one, so the key is refused with 400 APIKEY_INVALID "invalid scope: nope:read".',

  // ── 15 Hooks ─────────────────────────────────────────────────────────────────────────────
  'Create hook (inactive)':
    'Registers a PRE_TRANSACTION callback with timeout and retries. It is created with active: false so it never actually calls example.com during the tests.',
  'Get hook': 'Reads the hook back by its hook_ id.',
  'Update hook':
    'PUT replaces the whole hook definition: new url, type POST_TRANSACTION, timeout 15 and retry_count 2.',
  'List hooks by type': 'Lists hooks filtered by type=POST_TRANSACTION, which now includes the updated hook.',
  'NEG 400 HOOK_INVALID create hook without name':
    'A hook must have a name. Hook errors use the "bare" envelope, with code and message at the top level: 400 HOOK_INVALID "name is required".',
  'NEG 400 HOOK_INVALID create hook with relative url':
    'Jblink must be able to call the hook, so url must be an absolute http(s) URL of a public host. "not-a-url" is refused with 400 HOOK_INVALID.',
  'NEG 400 HOOK_INVALID create hook with unreadable body':
    'The body "garbage" is not JSON. Hook endpoints report even an unreadable body as 400 HOOK_INVALID, not GEN_MALFORMED_REQUEST.',
  'NEG 404 HOOK_NOT_FOUND get unknown hook': 'The hook_ id was never created, so the answer is 404 HOOK_NOT_FOUND.',
  'NEG 404 HOOK_NOT_FOUND update unknown hook': 'You cannot update a hook that does not exist: 404 HOOK_NOT_FOUND.',

  // ── 16 Reconciliation ────────────────────────────────────────────────────────────────────
  'Create matching rule':
    'Defines when an external record matches a ledger transaction: amount equal within 1% drift, and reference exactly equal. It gets a rule_ id with 2 criteria.',
  'Update matching rule': 'Tightens the rule to an exact amount match (drift 0).',
  'Upload CSV statement':
    'Uploads a bank statement CSV as multipart form data. The 200 reports 3 records and an upload_ id to reconcile against.',
  'Start reconciliation (upload)':
    'Starts a reconciliation of the uploaded statement against the ledger, using the rule and one-to-one matching. It returns a recon_ id while it runs.',
  'Start instant reconciliation':
    'Reconciles external transactions sent inline instead of uploaded. One external record mirrors the $1000 seed funding, so it should match.',
  'Get reconciliation':
    'Reads the instant run back. It has completed with exactly 1 match: the seed funding.',
  'Get upload reconciliation':
    'Reads the upload run. The sample CSV rows use references that do not exist in this run, so they come back unmatched.',
  'NEG 400 RECON_RULE_INVALID create rule without name':
    'A matching rule needs a name and at least one criterion. This one has neither, so it is refused with 400 RECON_RULE_INVALID.',
  'NEG 404 RECON_RULE_NOT_FOUND update unknown rule': 'The rule_ id was never created, so the answer is 404 RECON_RULE_NOT_FOUND.',
  'NEG 400 RECON_UPLOAD_FAILED JSON upload without url':
    'A JSON upload must point at a statement with "url". Without one there is no file to read, so the answer is 400 RECON_UPLOAD_FAILED.',
  'NEG 400 RECON_UPLOAD_HOST_NOT_ALLOWED form upload from a private host':
    'The server refuses to download from 127.0.0.1 or other private addresses, so a statement URL cannot be used to probe internal systems (SSRF protection): 400 RECON_UPLOAD_HOST_NOT_ALLOWED.',
  'NEG 400 RECON_UPLOAD_FAILED upload with no file or url':
    'The upload request carries neither a file nor a url, so there is nothing to import: 400 RECON_UPLOAD_FAILED "File upload failed".',
  'NEG 400 GEN_MALFORMED_REQUEST start without upload_id':
    'A reconciliation run must say which upload to reconcile. Without upload_id the request is incomplete: 400 GEN_MALFORMED_REQUEST "upload_id is required".',
  'NEG 400 RECON_EXTERNAL_TXNS_REQUIRED instant start without transactions':
    'An instant run reconciles the external_transactions in the body. None were sent, so the answer is 400 RECON_EXTERNAL_TXNS_REQUIRED.',
  'NEG 404 RECON_NOT_FOUND get unknown reconciliation': 'The recon_ id was never created, so the answer is 404 RECON_NOT_FOUND.',

  // ── 17 Search ────────────────────────────────────────────────────────────────────────────
  'Search transactions':
    'Full-text search for "seed" in reference and description. It needs Typesense (docker compose --profile search). Without it, 503 SRCH_FAILED "search is not enabled" is the expected answer.',
  'Multi-search':
    'Runs two searches (balances and ledgers) in one request and returns one result per search, or 503 SRCH_FAILED when search is off.',
  'Start reindex':
    'Rebuilds the search index from the database in the background: 202 started, 409 SRCH_REINDEX_IN_PROGRESS if one is already running, or 503 when search is off.',
  'Reindex progress':
    'Shows progress of the last reindex: 200 with progress, 404 SRCH_REINDEX_NOT_STARTED if none was ever run, or 503 when search is off.',
  'Search unknown collection is rejected':
    'You can only search the collections Jblink indexes, so no_such_collection is 400 SRCH_QUERY_INVALID (or 503 when search is off).',
  'Search without query_by is rejected':
    'query_by tells search which fields to look in and is required. Without it the answer is 400 SRCH_QUERY_INVALID (or 503 when search is off).',
  'Multi-search with no searches is rejected':
    'An empty searches list has nothing to run: 400 SRCH_QUERY_INVALID (or 503 when search is off).',

  // ── 18 Platform admin ────────────────────────────────────────────────────────────────────
  'Create tenant':
    'The platform admin creates a new isolated tenant with webhook settings and a custom rate limit (50 rps, burst 100). Its master key is shown once in this response, and the tenant starts ACTIVE.',
  'List tenants': 'Lists tenants page by page. The new tenant is included.',
  'Get tenant':
    'Reads the tenant back. The webhook secret is stored encrypted and is never returned.',
  'Suspend tenant':
    'PATCH status SUSPENDED switches the tenant off. From now on its master key and API keys get 403 TENANT_SUSPENDED.',
  'Rotate master key':
    'Issues a new master key for the tenant and returns it once. The old key stops working.',
  'Verify hash chain':
    'Replays every tenant\'s tamper-evident transaction hash chain and reports verified per tenant. On a stack where chain sealing is disabled (the default), chains are empty and verify trivially.',
  'NEG 403 AUTH_INSUFFICIENT_PERMISSIONS tenant key on /admin is refused':
    'A tenant master key is all-powerful inside its tenant but has no platform rights. /admin needs X-Platform-Key, so the answer is 403 AUTH_INSUFFICIENT_PERMISSIONS.',
  'Backup to disk': 'The platform admin triggers a pg_dump of the database to local disk. It answers "backup successful".',
  'Backup to S3 (MinIO)':
    'Same backup, uploaded to S3-compatible storage (MinIO in the local stack). It answers "backup successful".',
  'NEG 401 AUTH_MISSING_API_KEY admin without credential':
    'The admin API also requires a credential. With none, the answer is 401 AUTH_MISSING_API_KEY.',
  'NEG 401 AUTH_INVALID_API_KEY admin with wrong platform key':
    'An X-Platform-Key header is sent but its value is wrong, so authentication fails with 401 AUTH_INVALID_API_KEY.',
  'NEG 403 AUTH_INSUFFICIENT_PERMISSIONS verify-chain with tenant key':
    'Hash-chain verification spans every tenant, so it is platform-only. A tenant master key gets 403 AUTH_INSUFFICIENT_PERMISSIONS.',
  'NEG 400 GEN_VALIDATION_ERROR create tenant without name':
    'A tenant needs a name. An empty body is refused with 400 GEN_VALIDATION_ERROR.',
  'NEG 400 GEN_VALIDATION_ERROR set unknown tenant status':
    'Tenant status can only be ACTIVE or SUSPENDED. Tenants are never deleted this way, so "DELETED" is refused with 400 GEN_VALIDATION_ERROR.',
  'NEG 404 TENANT_NOT_FOUND get unknown tenant': 'The tnt_ id does not exist, so the answer is 404 TENANT_NOT_FOUND.',
  'NEG 404 TENANT_NOT_FOUND patch unknown tenant': 'You cannot change the status of a tenant that does not exist: 404 TENANT_NOT_FOUND.',
  'NEG 404 TENANT_NOT_FOUND rotate key of unknown tenant': 'There is no tenant to issue a key for: 404 TENANT_NOT_FOUND.',

  // ── 19 Cleanup ───────────────────────────────────────────────────────────────────────────
  'Delete monitor': 'Deletes the balance monitor created earlier and answers with a message.',
  'NEG 404 BAL_MONITOR_NOT_FOUND delete monitor again':
    'The monitor is already gone, so a second delete answers 404 BAL_MONITOR_NOT_FOUND. Deletes here are not silently idempotent.',
  'Delete hook': 'Deletes the hook created earlier.',
  'NEG 404 HOOK_NOT_FOUND delete hook again': 'The hook was already deleted, so deleting it again is 404 HOOK_NOT_FOUND.',
  'Delete matching rule': 'Deletes the reconciliation matching rule created earlier.',
  'NEG 404 RECON_RULE_NOT_FOUND delete rule again': 'The rule was already deleted, so a second delete is 404 RECON_RULE_NOT_FOUND.',
  'NEG 409 GEN_CONFLICT delete identity in use is refused':
    'Jane is still linked to balances and an account. Deleting her would leave them pointing at nothing, so the delete is refused with 409 GEN_CONFLICT.',
  'NEG 404 IDT_NOT_FOUND delete unknown identity': 'There is no identity with this id to delete: 404 IDT_NOT_FOUND.',
  'Revoke API key':
    'Revokes the read-only key for owner seed-user. The answer is 204 with no body, and the key stops working right away.',
  'Revoke again is idempotent':
    'Revoking an already-revoked key is harmless and answers 204 again, so a retried revoke is safe.',
  'NEG 404 APIKEY_NOT_FOUND revoke with another owner':
    'The key belongs to seed-user, not someone-else. For the master key the backend answers 404 APIKEY_NOT_FOUND rather than 403, so key ids cannot be probed across owners.',
  'NEG 401 AUTH_INVALID_API_KEY revoked key is rejected':
    'The revoked key is still sent, but a revoked key is treated like an unknown one: 401 AUTH_INVALID_API_KEY. This proves revocation takes effect.',
};
