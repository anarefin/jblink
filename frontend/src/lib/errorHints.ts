/**
 * Human hints for every Jblink error code (ledger-common/.../exception/ErrorCode.java).
 * `why`: what it means in plain English. `fix`: what to do next in this console.
 *
 * Keep this map complete: tests/coverage expects one entry per ErrorCode constant.
 * `status` is the code's catalogue status in ErrorCode.java (a few endpoints answer a different
 * HTTP status for the same code; the `why` text says so where it happens).
 */
export interface ErrorHint {
  status: number;
  why: string;
  fix: string;
}

export const ERROR_HINTS: Record<string, ErrorHint> = {
  // ── General ──────────────────────────────────────────────────────────────────────────────
  GEN_MALFORMED_REQUEST: {
    status: 400,
    why: 'The body could not be read: it is not valid JSON, the Content-Type is unsupported, or a field the endpoint must have (for example meta_data on /{id}/metadata, upload_id or strategy on /reconciliation/start) is missing.',
    fix: 'Check the body is complete JSON (matching braces, no trailing comma) and sent as application/json. Then add the field named in the error message.',
  },
  GEN_VALIDATION_ERROR: {
    status: 400,
    why: 'A field or query parameter is missing, empty or has the wrong type or range. Examples: limit=abc, a filter on an unknown field or with an unknown operator, a filter limit above 100, a blank name, or an unparseable duration.',
    fix: 'Read error_detail.message (and error_detail.details when present) for the field name, correct it and send again.',
  },
  GEN_MISSING_PARAMETER: {
    status: 400,
    why: 'A required query parameter, header or path value was not sent at all.',
    fix: 'The message names the parameter. Add it to the path or query string (for example ?timestamp=… or ?owner=…) and retry.',
  },
  GEN_BAD_REQUEST: {
    status: 400,
    why: 'The request is well-formed but points at something that cannot be used. For example, a balance was created in a ledger_id or with an identity_id your tenant does not have.',
    fix: 'Use an id you created yourself. Copy a real ldg_ or idt_ id from the Ledgers or Identities page (or "My test data"), or use general_ledger_id.',
  },
  GEN_NOT_FOUND: {
    status: 404,
    why: 'No route matches this method and path (also answered for 405 method-not-allowed), or the record does not exist.',
    fix: 'Check the path spelling and the HTTP method against the endpoint list on the feature page. The OpenAPI document at /v3/api-docs lists every route.',
  },
  GEN_CONFLICT: {
    status: 409,
    why: 'The action clashes with the current state. Typical cases: deleting an identity that balances or accounts still use, a balance changing under a concurrent write, a hold that already has a pending action queued, or a refund that applied only to some legs.',
    fix: 'Read the message. For an identity, unlink or delete what uses it first. For concurrency cases, wait a moment and retry the same request.',
  },
  GEN_RESOURCE_LOCKED: {
    status: 423,
    why: 'A skip_queue (synchronous) request could not get the lock on its balances within the wait timeout (3s by default) because another request was still writing them.',
    fix: 'Retry after the Retry-After delay (1 second), or drop skip_queue so the transaction goes through the queue and is applied by the worker.',
  },
  GEN_PAYLOAD_TOO_LARGE: {
    status: 413,
    why: 'The body is bigger than the server accepts: 5 MB for normal requests, and the multipart limit for file uploads.',
    fix: 'Send a smaller body. For bulk, split it into several requests. For a reconciliation statement, upload a smaller CSV.',
  },
  GEN_RATE_LIMITED: {
    status: 429,
    why: 'This caller has used up its request budget. Each tenant can set settings.rate_limit {rps, burst}, and repeated 401s from one address are throttled too. Async bulk batches beyond the per-node limit also answer 429.',
    fix: 'Wait the number of seconds in the Retry-After header, then retry. To test freely, raise the tenant\'s rate_limit on the Platform admin page (PATCH /admin/tenants/{id}).',
  },
  GEN_INTERNAL: {
    status: 500,
    why: 'Something failed inside the server. The message is always the fixed text "internal server error" so no internals leak.',
    fix: 'Not caused by your input. Check the backend logs (docker compose logs ledger) using the X-Request-Id from the response headers, then retry.',
  },

  // ── Authentication (401) ─────────────────────────────────────────────────────────────────
  AUTH_MISSING_API_KEY: {
    status: 401,
    why: 'No credential was sent. Every route except /, /health, readiness and /v3/api-docs needs an X-Jblink-Key (tenant routes) or X-Platform-Key (/admin, /backup).',
    fix: 'Pick a credential in the request editor: "Tenant master key" for tenant routes, "Platform admin key" for /admin/** and /backup.',
  },
  AUTH_INVALID_API_KEY: {
    status: 401,
    why: 'A key was sent but it is not recognised: wrong, malformed, revoked or from a rotated master key. On /admin it means the X-Platform-Key is wrong.',
    fix: 'Switch to "Tenant master key" or "Platform admin key". If you used "API key (scoped)", that key may have been revoked; create a new one on the API keys page.',
  },
  AUTH_EXPIRED_API_KEY: {
    status: 401,
    why: 'The API key is real, but its expires_at is in the past.',
    fix: 'Create a new key on the API keys page with expires_at in the future (for example 2030-01-01T00:00:00Z) and use it.',
  },
  AUTH_MISSING_PRINCIPAL: {
    status: 401,
    why: 'The caller authenticated but no tenant could be found for it. The usual cause is using the platform admin key on a tenant route such as /ledgers.',
    fix: 'Tenant routes need a tenant credential. Switch to "Tenant master key" or a scoped API key. Keep the platform key for /admin/** and /backup.',
  },
  AUTH_INVALID_BEARER_TOKEN: {
    status: 401,
    why: 'A Bearer token was sent but is wrong: it is not the exact metrics token on /metrics, or it is a JWT that fails validation.',
    fix: 'For /metrics pick the "Metrics bearer token" credential. Do not add your own Authorization header.',
  },
  AUTH_METRICS_TOKEN_REQUIRED: {
    status: 401,
    why: '/metrics is protected by its own token. The request had no Authorization header, or used a scheme other than Bearer. A tenant master key is not accepted here.',
    fix: 'Pick the "Metrics bearer token" credential for GET /metrics.',
  },

  // ── Authorization (403) ──────────────────────────────────────────────────────────────────
  AUTH_INSUFFICIENT_PERMISSIONS: {
    status: 403,
    why: 'You are authenticated but not allowed to do this. Either an API key lacks the resource:action scope (for example POST /ledgers needs ledgers:write), or a tenant key called a platform-only route (/admin/**, /backup).',
    fix: 'For tenant routes use the "Tenant master key" or create an API key with the needed scope on the API keys page. For /admin and /backup pick "Platform admin key".',
  },
  AUTH_UNKNOWN_RESOURCE: {
    status: 403,
    why: 'The scope table could not map the path to a known resource, so an API key cannot be judged and is refused. Odd paths (with ;, %, .., or a double slash) are refused for every caller.',
    fix: 'Check the path. Use a plain, canonical route from the feature page, or use the "Tenant master key", which is not limited by scopes.',
  },
  AUTH_MASTER_KEY_REQUIRED: {
    status: 403,
    why: 'Hook endpoints are special: an API key may use them only if it has the hooks:* scope (or *:*). Scopes like hooks:read alone are not enough.',
    fix: 'Use the "Tenant master key" for /hooks, or create an API key with hooks:* on the API keys page.',
  },
  AUTH_CROSS_OWNER_ACCESS: {
    status: 403,
    why: 'An API key tried to list, create or revoke API keys for a different owner. A key may manage only its own owner\'s keys.',
    fix: 'Drop the owner parameter (it defaults to the key\'s own owner) or use the "Tenant master key", which can manage any owner.',
  },
  AUTH_SCOPE_ESCALATION: {
    status: 403,
    why: 'An API key tried to create a key with scopes broader than its own, for example a ledgers:read key asking for *:*.',
    fix: 'Request only scopes the calling key already holds, or create the key with the "Tenant master key".',
  },
  AUTH_METRICS_DISABLED: {
    status: 403,
    why: 'The server runs metrics in secure mode but no metrics token is configured, so /metrics is closed whatever you send.',
    fix: 'Set the metrics token in the backend environment (see docker-compose.yaml) and restart. Then use the "Metrics bearer token" credential.',
  },

  // ── API keys ─────────────────────────────────────────────────────────────────────────────
  APIKEY_NOT_FOUND: {
    status: 404,
    why: 'No API key with this id exists for the given owner. With the master key, a key that belongs to another owner also answers 404, so ids cannot be probed.',
    fix: 'Copy the api_key_ id from GET /api-keys?owner=… and send the same owner value the key was created with.',
  },
  APIKEY_OWNER_REQUIRED: {
    status: 400,
    why: 'The master key has no owner of its own, so it must say whose keys it is creating, listing or revoking.',
    fix: 'Add "owner": "<any name>" to the create body, or ?owner=<name> to the list or revoke URL.',
  },
  APIKEY_INVALID: {
    status: 400,
    why: 'The key request is invalid: a scope is not resource:action with a known resource (ledgers, balances, accounts, identities, transactions, balance-monitors, hooks, api-keys, search, reconciliation, metadata, backup or *) and action (read, write, delete or *), or expires_at is in the past.',
    fix: 'Fix the scope list, for example ["ledgers:read", "balances:write"], and set expires_at to a future RFC 3339 time.',
  },

  // ── Transactions ─────────────────────────────────────────────────────────────────────────
  TXN_NOT_FOUND: {
    status: 404,
    why: 'No transaction with this txn_ id or reference exists in your tenant. A queued transfer\'s applied copy (<reference>_q) also answers 404 until the worker has processed it.',
    fix: 'Copy a real id from the Transactions page or "My test data". If you are polling a _q copy, wait a second and try again.',
  },
  TXN_INSUFFICIENT_FUNDS: {
    status: 400,
    why: 'The source balance does not have enough available money (balance minus held and queued debits), and overdraft is off or the overdraft_limit would be exceeded. @World gets no special treatment, so funding from it also needs allow_overdraft.',
    fix: 'Fund the source first (for example from @World with allow_overdraft: true), lower the amount, or set allow_overdraft: true on this request.',
  },
  TXN_INVALID_AMOUNT: {
    status: 400,
    why: 'The amount is unusable: missing (exactly one of amount or precise_amount is required, and amount: 0 counts as missing), negative, both sent, too many significant digits, or a commit amount of zero or less.',
    fix: 'Send exactly one positive amount, for example "amount": 10.5 with "precision": 100, or "precise_amount": 1050.',
  },
  TXN_PRECISION_NOT_INTEGER: {
    status: 400,
    why: 'precision must be a whole number such as 1, 100 or 1000. It is a multiplier (100 means cents), not a count of decimal places.',
    fix: 'Set "precision": 100 for 2-decimal currencies like USD. Use the same precision as the balance.',
  },
  TXN_INVALID_DISTRIBUTION: {
    status: 400,
    why: 'The split in sources or destinations does not add up: a negative share, more than one "left", percentages or fixed amounts that exceed the total, or shares that cannot place the whole amount.',
    fix: 'Each entry needs a distribution like "60%", a fixed amount like "25.00", or "left" (at most one) for the remainder. Make sure fixed plus percentage shares do not exceed the total.',
  },
  TXN_NOT_INFLIGHT: {
    status: 400,
    why: 'Commit or void works only on a hold (status INFLIGHT). This transaction is APPLIED, QUEUED or something else.',
    fix: 'Create a hold with "inflight": true on POST /transactions (the Holds page does this), then commit or void that txn_ id.',
  },
  TXN_COMMIT_AMOUNT_EXCEEDED: {
    status: 400,
    why: 'The commit amount is larger than the original hold, or larger than what is still uncommitted after earlier partial commits.',
    fix: 'Commit at most the remaining amount (the message shows Available), or omit amount to commit everything that is left.',
  },
  TXN_INVALID_STATUS_ACTION: {
    status: 400,
    why: 'The requested action does not fit. On PUT /transactions/inflight/{id} the status must be "commit" or "void". A refund works only on APPLIED or VOID transactions.',
    fix: 'Use {"status": "commit"} or {"status": "void"} for holds. For refunds, pick a transaction whose status is APPLIED.',
  },
  TXN_BULK_EMPTY: {
    status: 400,
    why: 'A bulk request had an empty list, so there is nothing to do.',
    fix: 'Put at least one item in "transactions" (bulk and bulk commit) or "transaction_ids" (bulk void).',
  },
  TXN_BULK_LIMIT_EXCEEDED: {
    status: 400,
    why: 'Too many items or legs in one bulk request. The default maximum is 10,000 transactions and 10,000 legs, where a split item counts one leg per entry.',
    fix: 'Split the batch into several smaller bulk requests.',
  },
  TXN_VALIDATION_ERROR: {
    status: 400,
    why: 'The transaction failed a rule other than the amount. Typical causes: a required field (currency, reference, description, source/destination) is blank, a date is not RFC 3339, the currency or precision differs from the balance, source and destination are the same balance, or an atomic bulk batch failed.',
    fix: 'Read error_detail.details for the field. Match the balance\'s currency and precision (see its Balances page), and use two different balances.',
  },
  TXN_DUPLICATE_REFERENCE: {
    status: 409,
    why: 'The reference has already been used and this request cannot be treated as a replay. Examples: a dry run, a bulk item, or a commit or void child reference that names a different action.',
    fix: 'Use a new unique reference. Tip: add {{run}} or a timestamp to references when testing.',
  },
  TXN_IDEMPOTENCY_MISMATCH: {
    status: 409,
    why: 'This reference was already used for a transaction with a different body. References are idempotency keys, so the backend refuses rather than guess which one you meant.',
    fix: 'Use a new unique reference, or resend the exact original body to get the original result back (200, Idempotent-Replayed: true).',
  },
  TXN_ALREADY_COMMITTED: {
    status: 409,
    why: 'The hold has already been committed in full, so there is nothing left to commit or void.',
    fix: 'Nothing to do. Create a new hold if you want to test commit or void again.',
  },
  TXN_ALREADY_VOIDED: {
    status: 409,
    why: 'The hold was already voided (released), so it cannot be committed or voided again.',
    fix: 'Create a new hold on the Holds page and act on that one.',
  },
  TXN_ALREADY_REVERSED: {
    status: 409,
    why: 'This transaction has already been corrected, by a reversal (reference <id>_reversal) or a refund. A transaction is corrected only once.',
    fix: 'Nothing to do. Look at its children (parent_transaction = this id) to find the correction.',
  },
  TXN_ALREADY_REFUNDED: {
    status: 409,
    why: 'This transaction has already been refunded. Each transaction can be refunded only once (its refund has reference <id>_refund).',
    fix: 'Nothing to do. To test again, make a new APPLIED transaction and refund that.',
  },

  // ── Balances ─────────────────────────────────────────────────────────────────────────────
  BAL_NOT_FOUND: {
    status: 404,
    why: 'No balance with this bln_ id (or this indicator and currency) exists in your tenant.',
    fix: 'Copy an id from the Balances page or "My test data". For indicator lookups, both the @name and the currency must match.',
  },
  BAL_HISTORY_NOT_FOUND: {
    status: 404,
    why: 'Reserved for missing balance history. The current backend does not send it: an unknown balance answers BAL_NOT_FOUND, and a time before any activity answers zeros.',
    fix: 'Check the balance id. If you see this, the backend version differs from this console.',
  },
  BAL_MONITOR_NOT_FOUND: {
    status: 404,
    why: 'No balance monitor with this mon_ id exists, for example because it was already deleted.',
    fix: 'Copy an id from GET /balance-monitors on the Balance monitors page.',
  },
  BAL_INVALID_TIMESTAMP: {
    status: 400,
    why: 'The timestamp for "balance at" is missing or not an ISO 8601 / RFC 3339 date-time with a timezone.',
    fix: 'Use something like ?timestamp=2024-01-01T15:04:05Z (the Z or an offset is required).',
  },
  BAL_VALIDATION_ERROR: {
    status: 400,
    why: 'The create-balance body breaks a rule: ledger_id or currency missing, precision not a whole number, an indicator outside the general ledger or not starting with @, an unknown allocation_strategy, or track_fund_lineage without identity_id.',
    fix: 'Check the "errors" map in the response. A minimal body is {"ledger_id": "<ldg_ id>", "currency": "USD", "precision": 100}.',
  },

  // ── Ledgers & accounts ───────────────────────────────────────────────────────────────────
  LGR_NOT_FOUND: {
    status: 404,
    why: 'No ledger with this ldg_ id exists in your tenant.',
    fix: 'Copy an id from the Ledgers page, or use general_ledger_id for the built-in general ledger.',
  },
  LGR_DUPLICATE: {
    status: 409,
    why: 'Reserved for a duplicate ledger. The current backend does not send it, because ledger names do not have to be unique.',
    fix: 'If you see this, the backend version differs from this console. Try a different name.',
  },
  ACC_NOT_FOUND: {
    status: 404,
    why: 'No account with this acc_ id exists in your tenant.',
    fix: 'Copy an id from GET /accounts on the Accounts page.',
  },
  ACC_DUPLICATE: {
    status: 409,
    why: 'An account with this bank account number already exists.',
    fix: 'Use another "number". GET /mocked-account gives you a fresh 10-digit one.',
  },
  ACC_GENERATION_FAILED: {
    status: 500,
    why: 'The server could not generate an account number or create the account.',
    fix: 'Pass your own "number" in the body (or one from GET /mocked-account), and check the backend logs if it keeps happening.',
  },

  // ── Identities ───────────────────────────────────────────────────────────────────────────
  IDT_NOT_FOUND: {
    status: 404,
    why: 'No identity with this idt_ id exists in your tenant. Endpoints that link something to an identity (balances, accounts) answer this too.',
    fix: 'Copy an id from the Identities page or "My test data".',
  },
  IDT_VALIDATION_ERROR: {
    status: 400,
    why: 'An identity field is invalid. Most often dob is neither a date (YYYY-MM-DD) nor an RFC 3339 timestamp.',
    fix: 'Send "dob": "1990-05-01" (or "1990-05-01T00:00:00Z").',
  },
  IDT_FIELD_NOT_TOKENIZABLE: {
    status: 400,
    why: 'Only certain personal fields (such as first_name, last_name, email_address, phone_number, street, post_code) can be tokenized. The field you named is not one of them, or does not exist.',
    fix: 'Use one of the tokenizable field names, for example email_address.',
  },
  IDT_FIELD_NOT_TOKENIZED: {
    status: 400,
    why: 'You asked to detokenize a field that is stored as plain text, so there is nothing to reverse.',
    fix: 'Tokenize the field first (POST /identities/{id}/tokenize/{field}). On this stack tokenization may be disabled, so this answer is expected.',
  },
  IDT_FIELD_NOT_FOUND: {
    status: 400,
    why: 'Reserved for a field the identity does not have. The current backend reports unknown fields as IDT_FIELD_NOT_TOKENIZABLE instead.',
    fix: 'Check the field name against the identity\'s JSON.',
  },
  IDT_FIELD_ALREADY_TOKENIZED: {
    status: 409,
    why: 'The field is already tokenized, so it cannot be tokenized again.',
    fix: 'Nothing to do. Check GET /identities/{id}/tokenized-fields, or detokenize first if you want to repeat the test.',
  },
  IDT_TOKENIZATION_DISABLED: {
    status: 403,
    why: 'Tokenization needs an encryption key, and none is configured (JBLINK_TOKENIZATION_SECRET is unset), so every tokenize call is refused.',
    fix: 'Expected on a default local stack. To enable it, set JBLINK_TOKENIZATION_SECRET (32 bytes or base64 of 32) in the backend environment and restart.',
  },

  // ── Reconciliation ───────────────────────────────────────────────────────────────────────
  RECON_NOT_FOUND: {
    status: 404,
    why: 'No reconciliation run with this recon_ id exists.',
    fix: 'Use the recon_ id returned by POST /reconciliation/start or /start-instant.',
  },
  RECON_RULE_NOT_FOUND: {
    status: 404,
    why: 'No matching rule with this rule_ id exists, for example because it was deleted. A start request naming an unknown rule answers this too.',
    fix: 'Create a rule on the Reconciliation page and use its rule_ id.',
  },
  RECON_UPLOAD_FAILED: {
    status: 400,
    why: 'The statement upload is unusable: no file and no url was sent, the CSV or JSON could not be parsed, or a statement id appears twice.',
    fix: 'Send multipart/form-data with a "file" part (a CSV with id, amount, currency, reference, description, date) plus "source", or a "url" to a public file.',
  },
  RECON_UPLOAD_URL_INVALID: {
    status: 400,
    why: 'The "url" given for the statement is not a valid absolute http(s) URL.',
    fix: 'Use a full URL such as https://example.com/statement.csv, or upload the file directly.',
  },
  RECON_UPLOAD_HOST_NOT_ALLOWED: {
    status: 400,
    why: 'The statement URL points at a private, loopback or otherwise blocked host (for example 127.0.0.1). The server refuses to fetch it so it cannot be used to reach internal systems.',
    fix: 'Upload the file directly as multipart "file", or use a URL on a public host.',
  },
  RECON_RULE_INVALID: {
    status: 400,
    why: 'The matching rule is invalid: no name, no criteria, or a criterion with an unknown field (amount, date, description, reference, currency) or operator (equals, greater_than, less_than, contains), or a drift out of range.',
    fix: 'Give it a name and at least one criterion, e.g. {"field": "amount", "operator": "equals", "allowable_drift": 0.01}. Amount drift is a fraction between 0 and 1.',
  },
  RECON_MATCHING_RULES_REQUIRED: {
    status: 400,
    why: 'A reconciliation run needs at least one matching rule, but matching_rule_ids was empty or missing.',
    fix: 'Add "matching_rule_ids": ["<rule_ id>"]. Create a rule first on the Reconciliation page.',
  },
  RECON_EXTERNAL_TXNS_REQUIRED: {
    status: 400,
    why: 'An instant reconciliation compares the external transactions you send in the body, and none were sent.',
    fix: 'Add "external_transactions": [{ "id", "amount", "currency", "reference", "description", "date" }] with at least one item.',
  },
  RECON_UPLOAD_PROCESSING_FAILED: {
    status: 500,
    why: 'The upload was accepted but could not be stored or downloaded: the remote URL answered non-2xx, was too big, or storage failed.',
    fix: 'Check the URL works in a browser, or upload the file directly. If it keeps failing, check the backend logs.',
  },
  RECON_START_FAILED: {
    status: 500,
    why: 'An unexpected failure happened while recording the reconciliation run.',
    fix: 'Not your input. Retry, and check the backend logs with the X-Request-Id.',
  },

  // ── Metadata ─────────────────────────────────────────────────────────────────────────────
  META_ENTITY_NOT_FOUND: {
    status: 404,
    why: 'The id has a supported prefix (txn_, ldg_, bln_, idt_) but no such record exists in your tenant.',
    fix: 'Copy a real id from "My test data" and call POST /{id}/metadata again.',
  },
  META_UNSUPPORTED_ENTITY: {
    status: 400,
    why: 'Metadata can be merged only on transactions (txn_), ledgers (ldg_), balances (bln_) and identities (idt_). The id prefix you used is not one of them.',
    fix: 'Use an id starting with txn_, ldg_, bln_ or idt_.',
  },
  META_INVALID_ENTITY_ID: {
    status: 400,
    why: 'The path segment does not look like an id at all. Ids are a lower-case prefix, an underscore, then the id (e.g. bln_01a2…).',
    fix: 'Put a full id in the path: POST /bln_…/metadata.',
  },

  // ── Hooks ────────────────────────────────────────────────────────────────────────────────
  HOOK_NOT_FOUND: {
    status: 404,
    why: 'No hook with this hook_ id exists, for example because it was already deleted.',
    fix: 'Copy an id from GET /hooks on the Hooks page.',
  },
  HOOK_INVALID: {
    status: 400,
    why: 'The hook definition is invalid or unreadable: name, url or type missing, url not an absolute public http(s) URL, type not PRE_TRANSACTION or POST_TRANSACTION, or timeout or retry_count out of range. Hook errors use the "bare" envelope with code and message at the top level.',
    fix: 'Send {"name": "…", "url": "https://example.com/hook", "type": "PRE_TRANSACTION"} as valid JSON.',
  },
  HOOK_OPERATION_FAILED: {
    status: 500,
    why: 'Reserved for a hook storage failure. The current backend does not send it.',
    fix: 'Retry, and check the backend logs if it happens.',
  },

  // ── Queue, search, admin ─────────────────────────────────────────────────────────────────
  QUEUE_BACKPRESSURE: {
    status: 503,
    why: 'The transaction queue is overloaded (Redis near its memory limit, too many pending tasks, or the tenant\'s pending-queue quota reached), so new queued transactions are refused before anything is written.',
    fix: 'Retry later, or send with "skip_queue": true to apply synchronously. Locally, check the worker is running so the queue drains.',
  },
  SRCH_QUERY_INVALID: {
    status: 400,
    why: 'The search request is invalid: unknown collection, missing query_by, empty searches list, or an unbalanced filter_by.',
    fix: 'Use a collection such as transactions, balances or ledgers and always include "q" and "query_by".',
  },
  SRCH_FAILED: {
    status: 500,
    why: 'Search failed or is not enabled. Typesense runs only with `docker compose --profile search`. When search is simply disabled, the search endpoints answer HTTP 503 with this code instead of 500.',
    fix: 'Start the stack with `docker compose --profile search up -d`, then reindex (POST /search/reindex). Without it, a 503 here is expected.',
  },
  SRCH_REINDEX_IN_PROGRESS: {
    status: 409,
    why: 'A reindex is already running for your tenant. The response carries its current progress.',
    fix: 'Wait, and watch GET /search/reindex until it finishes, then start another if needed.',
  },
  SRCH_REINDEX_NOT_STARTED: {
    status: 404,
    why: 'You asked for reindex progress, but no reindex has been run yet.',
    fix: 'Start one with POST /search/reindex first.',
  },
  ADMIN_BACKUP_FAILED: {
    status: 500,
    why: 'The database backup (pg_dump to disk, or the upload to S3 or MinIO) failed on the server. Backup errors use the "nested" envelope where "error" is an object.',
    fix: 'Check pg_dump and the S3/MinIO settings in the backend environment and the backend logs. Use the "Platform admin key".',
  },
  TENANT_NOT_FOUND: {
    status: 404,
    why: 'No tenant with this tnt_ id exists (platform admin API).',
    fix: 'List tenants with GET /admin/tenants (Platform admin key) and copy a real tnt_ id.',
  },
  TENANT_SUSPENDED: {
    status: 403,
    why: 'The tenant behind this key has been suspended, so every call with its master key or API keys is refused.',
    fix: 'Reactivate it on the Platform admin page: PATCH /admin/tenants/{id} with {"status": "ACTIVE"}.',
  },
};

export const UI_HINTS: Record<string, ErrorHint> = {
  UI_PROXY_FORBIDDEN: {
    status: 403,
    why: 'The console proxy refused the request before it reached Jblink: it had no valid x-ui-cred header, came from another site, or used a Host not in JBLINK_UI_ALLOWED_HOSTS.',
    fix: 'Send requests from the console UI itself (or add -H "x-ui-cred: master" when using curl against the proxy). Open the console on an allowed host, or set JBLINK_UI_ALLOWED_HOSTS.',
  },
  UI_PROXY_ERROR: {
    status: 502,
    why: 'The test console could not reach the Jblink backend.',
    fix: 'Start the backend: `docker compose up -d` and wait until /health shows UP.',
  },
};

export function hintFor(code: string | undefined): ErrorHint | undefined {
  if (!code) return undefined;
  return ERROR_HINTS[code] ?? UI_HINTS[code];
}
