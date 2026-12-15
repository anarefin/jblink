/**
 * Human hints for every Jblink error code (src/main/java/com/jblink/ledger/common/exception/ErrorCode.java).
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
    fix: 'The message names the parameter. Add it to the path or query string (for example ?timestamp=…) and retry.',
  },
  GEN_BAD_REQUEST: {
    status: 400,
    why: 'The request is well-formed but points at something that cannot be used. For example, a balance was created in a ledger_id that does not exist.',
    fix: 'Use an id you created yourself. Copy a real ldg_ id from the Ledgers page (or "My test data"), or use general_ledger_id.',
  },
  GEN_NOT_FOUND: {
    status: 404,
    why: 'No route matches this method and path (also answered for 405 method-not-allowed), or the record does not exist.',
    fix: 'Check the path spelling and the HTTP method against the endpoint list on the feature page. The OpenAPI document at /v3/api-docs lists every route.',
  },
  GEN_CONFLICT: {
    status: 409,
    why: 'The action clashes with the current state. Typical cases: a balance changing under a concurrent write, a hold that already has a pending action queued, or a refund that applied only to some legs.',
    fix: 'Read the message. For concurrency cases, wait a moment and retry the same request.',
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
    why: 'This caller has used up its request budget (a token bucket of rps requests per second plus a burst). Async bulk batches beyond the per-node limit also answer 429.',
    fix: 'Wait the number of seconds in the Retry-After header, then retry.',
  },
  GEN_INTERNAL: {
    status: 500,
    why: 'Something failed inside the server. The message is always the fixed text "internal server error" so no internals leak.',
    fix: 'Not caused by your input. Check the backend logs (docker compose logs ledger) using the X-Request-Id from the response headers, then retry.',
  },

  // ── Authentication (401) ─────────────────────────────────────────────────────────────────
  AUTH_MISSING_PRINCIPAL: {
    status: 401,
    why: 'No verified caller identity reached the ledger. Envoy normally adds it (the caller\'s SPIFFE ID, in X-Forwarded-Client-Cert) after checking the client certificate, so the usual cause is calling the ledger directly instead of through Envoy, or a certificate whose SPIFFE ID the ledger does not know.',
    fix: 'Call through Envoy (https://localhost:8443) with a certificate from dev-certs/. In this console, use the "Console identity (mTLS)" credential.',
  },
  AUTH_INVALID_BEARER_TOKEN: {
    status: 401,
    why: 'A Bearer token was sent on /metrics but it is not the exact metrics token (JBLINK_METRICS_TOKEN).',
    fix: 'For /metrics pick the "Console identity + metrics token" credential. Do not add your own Authorization header.',
  },
  AUTH_METRICS_TOKEN_REQUIRED: {
    status: 401,
    why: '/metrics is protected by its own token on top of the client certificate. The request had no Authorization header, or used a scheme other than Bearer.',
    fix: 'Pick the "Console identity + metrics token" credential for GET /metrics.',
  },

  // ── Authorization (403) ──────────────────────────────────────────────────────────────────
  AUTH_INSUFFICIENT_PERMISSIONS: {
    status: 403,
    why: 'The ledger knows who you are (the SPIFFE ID from your client certificate) but none of that identity\'s roles allows this. Moving money needs poster, reading needs reader, /admin/** needs admin and reconciliation needs ops_recon.',
    fix: 'Use an identity that has the role. In this console pick "Console identity (mTLS)": spiffe://jblink.local/console has admin, poster, reader and ops_recon.',
  },
  AUTH_UNKNOWN_RESOURCE: {
    status: 403,
    why: 'The ledger could not map the path to a known resource, so it cannot decide which role is needed and refuses. Odd paths (with ;, %, .., or a double slash) are refused for every caller.',
    fix: 'Check the path. Use a plain, canonical route from the feature page.',
  },
  AUTH_METRICS_DISABLED: {
    status: 403,
    why: 'The server runs metrics in secure mode but no metrics token is configured, so /metrics is closed whatever you send.',
    fix: 'Set the metrics token in the backend environment (see docker-compose.yaml) and restart. Then use the "Console identity + metrics token" credential.',
  },


  // ── Transactions ─────────────────────────────────────────────────────────────────────────
  TXN_NOT_FOUND: {
    status: 404,
    why: 'No transaction with this txn_ id or reference exists. A queued transfer\'s applied copy (<reference>_q) also answers 404 until the worker has processed it.',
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
    why: 'No balance with this bln_ id (or this indicator and currency) exists.',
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
    why: 'The create-balance body breaks a rule: ledger_id or currency missing, precision not a whole number, an indicator outside the general ledger or not starting with @, or a removed fund-lineage field (track_fund_lineage, allocation_strategy).',
    fix: 'Check the "errors" map in the response. A minimal body is {"ledger_id": "<ldg_ id>", "currency": "USD", "precision": 100}.',
  },
  BAL_ALREADY_HOT: {
    status: 409,
    why: 'POST /balances/{id}/shard was sent for a balance that is already hot (sharded). The shard count is fixed once set.',
    fix: 'Nothing to do: the balance is already sharded. GET /balances/{id} shows its shard_count.',
  },
  BAL_HAS_INFLIGHT: {
    status: 409,
    why: 'POST /balances/{id}/shard was refused because the balance holds inflight (held) money. A balance is made hot only when nothing is on hold.',
    fix: 'Commit or void its holds on the Holds page (inflight_balance back to 0), then send the request again.',
  },

  // ── Ledgers ───────────────────────────────────────────────────────────────────────────
  LGR_NOT_FOUND: {
    status: 404,
    why: 'No ledger with this ldg_ id exists.',
    fix: 'Copy an id from the Ledgers page, or use general_ledger_id for the built-in general ledger.',
  },
  LGR_DUPLICATE: {
    status: 409,
    why: 'Reserved for a duplicate ledger. The current backend does not send it, because ledger names do not have to be unique.',
    fix: 'If you see this, the backend version differs from this console. Try a different name.',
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
    why: 'The id has a supported prefix (txn_, ldg_, bln_) but no such record exists.',
    fix: 'Copy a real id from "My test data" and call POST /{id}/metadata again.',
  },
  META_UNSUPPORTED_ENTITY: {
    status: 400,
    why: 'Metadata can be merged only on transactions (txn_), ledgers (ldg_) and balances (bln_). The id prefix you used is not one of them (identities, idt_, were removed).',
    fix: 'Use an id starting with txn_, ldg_ or bln_.',
  },
  META_INVALID_ENTITY_ID: {
    status: 400,
    why: 'The path segment does not look like an id at all. Ids are a lower-case prefix, an underscore, then the id (e.g. bln_01a2…).',
    fix: 'Put a full id in the path: POST /bln_…/metadata.',
  },

  // ── Queue, admin ─────────────────────────────────────────────────────────────────────────
  QUEUE_BACKPRESSURE: {
    status: 503,
    why: 'The transaction queue is overloaded (Redis near its memory limit, too many pending tasks, or the pending-queue quota reached), so new queued transactions are refused before anything is written.',
    fix: 'Retry later, or send with "skip_queue": true to apply synchronously. Locally, check the worker is running so the queue drains.',
  },
};

export const UI_HINTS: Record<string, ErrorHint> = {
  UI_PROXY_FORBIDDEN: {
    status: 403,
    why: 'The console proxy refused the request before it reached Jblink: it had no valid x-ui-cred header, came from another site, or used a Host not in JBLINK_UI_ALLOWED_HOSTS.',
    fix: 'Send requests from the console UI itself (or add -H "x-ui-cred: console" when using curl against the proxy). Open the console on an allowed host, or set JBLINK_UI_ALLOWED_HOSTS.',
  },
  UI_PROXY_ERROR: {
    status: 502,
    why: 'The test console could not reach the Jblink backend through Envoy over mTLS: the stack is down, the console\'s certificate files are missing, or (with the "No certificate" credential) Envoy refused a caller without a certificate, which is expected.',
    fix: 'Start the stack with `docker compose up -d` and wait until /health shows UP. If the message says certificate files are missing, run `scripts/dev-certs.sh` from the repo root.',
  },
};

export function hintFor(code: string | undefined): ErrorHint | undefined {
  if (!code) return undefined;
  return ERROR_HINTS[code] ?? UI_HINTS[code];
}
