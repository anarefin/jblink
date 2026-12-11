// Build index.html from template.html + data/*.json, and check coverage against the OpenAPI snapshot.
import fs from 'node:fs';
import path from 'node:path';

const dir = path.dirname(new URL(import.meta.url).pathname);
const repo = process.argv[2] || path.resolve(dir, "../..");
const tpl = fs.readFileSync(path.join(dir, 'template.html'), 'utf8');

const files = ['a.json', 'b.json', 'c.json'].map(f => path.join(dir, 'data', f)).filter(f => fs.existsSync(f));
const eps = files.flatMap(f => JSON.parse(fs.readFileSync(f, 'utf8')));

// ---- validation
const req = ['group', 'slug', 'title', 'method', 'path', 'summary', 'auth', 'response', 'examples'];
const slugs = new Set();
const problems = [];
for (const e of eps) {
  for (const k of req) if (e[k] == null) problems.push(`${e.slug}: missing ${k}`);
  if (slugs.has(e.slug)) problems.push(`duplicate slug ${e.slug}`);
  slugs.add(e.slug);
  if (!e.examples?.responses?.length) problems.push(`${e.slug}: no example responses`);
  if (/blnk/i.test(JSON.stringify(e))) problems.push(`${e.slug}: contains forbidden word`);
}
const guides = ['introduction', 'authentication', 'core-concepts', 'errors', 'pagination', 'idempotency', 'rate-limits', 'webhooks', 'recipes'];
for (const e of eps) for (const r of e.related || []) if (!slugs.has(r) && !guides.includes(r) && r !== 'commit-inflight') problems.push(`${e.slug}: related -> unknown ${r}`);
for (const m of tpl.matchAll(/href="#([a-z0-9-]+)"/g)) if (!slugs.has(m[1]) && !guides.includes(m[1])) problems.push(`template link -> unknown #${m[1]}`);

// ---- coverage vs OpenAPI
if (repo) {
  const spec = JSON.parse(fs.readFileSync(path.join(repo, 'frontend/openapi/jblink-openapi.json'), 'utf8'));
  const have = new Set(eps.map(e => e.method + ' ' + e.path.replace(/\{[^}]+\}/g, '{}')));
  for (const [p, o] of Object.entries(spec.paths)) for (const m of Object.keys(o)) {
    if (!['get', 'post', 'put', 'patch', 'delete'].includes(m)) continue;
    const key = m.toUpperCase() + ' ' + p.replace(/\{[^}]+\}/g, '{}');
    if (!have.has(key)) problems.push(`NOT DOCUMENTED: ${key}`);
  }
}

// ---- error catalogue: [code, status, meaning]
const ERRORS = [
  ['GEN_MALFORMED_REQUEST', 400, 'The body is not valid JSON, has the wrong content type, or a field has the wrong type.'],
  ['GEN_VALIDATION_ERROR', 400, 'A field failed validation; see `errors` and `message`.'],
  ['GEN_MISSING_PARAMETER', 400, 'A required query or path parameter is missing.'],
  ['GEN_BAD_REQUEST', 400, 'The request is not valid for the current state, for example it references an unknown ledger.'],
  ['GEN_NOT_FOUND', 404, 'No such route or method.'],
  ['GEN_CONFLICT', 409, 'A concurrent change or a reference that is still in use; re-read and decide.'],
  ['GEN_PAYLOAD_TOO_LARGE', 413, 'Body over 5 MB, or upload over 256 MB.'],
  ['GEN_RESOURCE_LOCKED', 423, 'A balance is locked by another transaction. Nothing was written; retry after `Retry-After`.'],
  ['GEN_RATE_LIMITED', 429, 'Too many requests; retry after `Retry-After`.'],
  ['GEN_INTERNAL', 500, 'Unexpected server error. Retry with the same reference; report the `X-Request-Id` if it persists.'],
  ['AUTH_MISSING_API_KEY', 401, 'No credential was sent.'],
  ['AUTH_INVALID_API_KEY', 401, 'The key is unknown, wrong or revoked.'],
  ['AUTH_EXPIRED_API_KEY', 401, 'The API key has expired.'],
  ['AUTH_MISSING_PRINCIPAL', 401, 'The credential does not resolve to a tenant for this route.'],
  ['AUTH_INVALID_BEARER_TOKEN', 401, 'The bearer token failed verification.'],
  ['AUTH_METRICS_TOKEN_REQUIRED', 401, 'The metrics endpoint needs its bearer token (operators only).'],
  ['AUTH_INSUFFICIENT_PERMISSIONS', 403, 'The key lacks the scope named in the message.'],
  ['AUTH_UNKNOWN_RESOURCE', 403, 'The path maps to no known resource or is not canonical.'],
  ['AUTH_MASTER_KEY_REQUIRED', 403, 'Hooks management needs the master key, a `tenant_admin` JWT or `hooks:*`.'],
  ['AUTH_CROSS_OWNER_ACCESS', 403, 'An API key tried to manage keys of another owner.'],
  ['AUTH_SCOPE_ESCALATION', 403, 'An API key tried to create a key with scopes it does not hold.'],
  ['AUTH_METRICS_DISABLED', 403, 'Metrics are disabled on this server (operators only).'],
  ['APIKEY_NOT_FOUND', 404, 'No such API key for this owner.'],
  ['APIKEY_OWNER_REQUIRED', 400, '`owner` is required when the master key manages keys.'],
  ['APIKEY_INVALID', 400, 'The API key request is invalid, for example an unknown scope.'],
  ['TXN_NOT_FOUND', 404, 'No such transaction.'],
  ['TXN_INSUFFICIENT_FUNDS', 400, 'The source balance cannot cover the amount within its overdraft rules.'],
  ['TXN_INVALID_AMOUNT', 400, 'Amount missing, negative, too precise, or both `amount` and `precise_amount` sent.'],
  ['TXN_PRECISION_NOT_INTEGER', 400, '`precision` must be a whole number.'],
  ['TXN_INVALID_DISTRIBUTION', 400, 'A split distribution is malformed or does not add up.'],
  ['TXN_NOT_INFLIGHT', 400, 'The transaction is not an inflight hold.'],
  ['TXN_COMMIT_AMOUNT_EXCEEDED', 400, 'The commit amount is more than what remains on hold.'],
  ['TXN_INVALID_STATUS_ACTION', 400, 'The action is not allowed, e.g. status other than `commit`/`void`, or refunding a non-final transaction.'],
  ['TXN_BULK_EMPTY', 400, 'The bulk request has no transactions.'],
  ['TXN_BULK_LIMIT_EXCEEDED', 400, 'Too many items or legs in one bulk request.'],
  ['TXN_VALIDATION_ERROR', 400, 'A transaction field failed validation, including a precision or currency mismatch with a balance.'],
  ['TXN_DUPLICATE_REFERENCE', 409, 'The reference is already used by a different operation.'],
  ['TXN_IDEMPOTENCY_MISMATCH', 409, 'The reference exists with a different request. Do not retry; fix the caller.'],
  ['TXN_ALREADY_COMMITTED', 409, 'The hold is already fully committed.'],
  ['TXN_ALREADY_VOIDED', 409, 'The hold is already voided.'],
  ['TXN_ALREADY_REFUNDED', 409, 'The transaction was already refunded.'],
  ['TXN_ALREADY_REVERSED', 409, 'The transaction was already corrected, by a reversal or a refund.'],
  ['BAL_NOT_FOUND', 404, 'No such balance.'],
  ['BAL_HISTORY_NOT_FOUND', 404, 'No balance history at the requested time.'],
  ['BAL_MONITOR_NOT_FOUND', 404, 'No such balance monitor.'],
  ['BAL_INVALID_TIMESTAMP', 400, '`timestamp` is missing or not RFC 3339.'],
  ['BAL_VALIDATION_ERROR', 400, 'A balance field failed validation.'],
  ['LGR_NOT_FOUND', 404, 'No such ledger.'],
  ['LGR_DUPLICATE', 409, 'A ledger with this identity already exists.'],
  ['ACC_NOT_FOUND', 404, 'No such account.'],
  ['ACC_DUPLICATE', 409, 'An account with this number already exists.'],
  ['ACC_GENERATION_FAILED', 500, 'The account-number service failed to generate a number.'],
  ['IDT_NOT_FOUND', 404, 'No such identity.'],
  ['IDT_VALIDATION_ERROR', 400, 'An identity field failed validation, e.g. a malformed `dob`.'],
  ['IDT_FIELD_NOT_TOKENIZABLE', 400, 'This field cannot be tokenized.'],
  ['IDT_FIELD_NOT_TOKENIZED', 400, 'The field is not tokenized, so it cannot be detokenized.'],
  ['IDT_FIELD_NOT_FOUND', 400, 'Unknown identity field.'],
  ['IDT_FIELD_ALREADY_TOKENIZED', 409, 'The field is already tokenized.'],
  ['IDT_TOKENIZATION_DISABLED', 403, 'Tokenization is not configured on this server.'],
  ['RECON_NOT_FOUND', 404, 'No such reconciliation.'],
  ['RECON_RULE_NOT_FOUND', 404, 'No such matching rule.'],
  ['RECON_UPLOAD_FAILED', 400, 'No file or URL was provided, or the content type is not supported.'],
  ['RECON_UPLOAD_URL_INVALID', 400, 'The upload URL is malformed or resolves to a private address.'],
  ['RECON_UPLOAD_HOST_NOT_ALLOWED', 400, 'The upload URL host is not on the server allow-list.'],
  ['RECON_RULE_INVALID', 400, 'The matching rule is invalid.'],
  ['RECON_MATCHING_RULES_REQUIRED', 400, 'At least one matching rule ID is required.'],
  ['RECON_EXTERNAL_TXNS_REQUIRED', 400, 'Instant reconciliation needs `external_transactions`.'],
  ['RECON_UPLOAD_PROCESSING_FAILED', 500, 'The uploaded file could not be processed.'],
  ['RECON_START_FAILED', 500, 'The reconciliation could not be started.'],
  ['META_ENTITY_NOT_FOUND', 404, 'No object with this ID.'],
  ['META_UNSUPPORTED_ENTITY', 400, 'Metadata cannot be updated for this ID prefix.'],
  ['META_INVALID_ENTITY_ID', 400, 'The ID is malformed.'],
  ['HOOK_NOT_FOUND', 404, 'No such hook.'],
  ['HOOK_INVALID', 400, 'The hook definition is invalid.'],
  ['HOOK_OPERATION_FAILED', 500, 'The hook could not be saved.'],
  ['QUEUE_BACKPRESSURE', 503, 'The transaction queue is under pressure; back off and retry with the same reference.'],
  ['SRCH_QUERY_INVALID', 400, 'The search body is invalid.'],
  ['SRCH_FAILED', 500, 'The search failed. Returned as `503` when search is not enabled on the server.'],
  ['SRCH_REINDEX_IN_PROGRESS', 409, 'A reindex is already running.'],
  ['SRCH_REINDEX_NOT_STARTED', 404, 'No reindex has been run.'],
  ['ADMIN_BACKUP_FAILED', 500, 'The backup failed (operators only).'],
  ['TENANT_NOT_FOUND', 404, 'No such tenant (operators only).'],
  ['TENANT_SUSPENDED', 403, 'The tenant is suspended.'],
];
// check against ErrorCode.java
if (repo) {
  const src = fs.readFileSync(path.join(repo, 'ledger-common/src/main/java/com/jblink/ledger/common/exception/ErrorCode.java'), 'utf8');
  const java = [...src.matchAll(/^\s+([A-Z_]+)\((\d+)\)/gm)].map(m => [m[1], +m[2]]);
  const mine = new Map(ERRORS.map(([c, s]) => [c, s]));
  for (const [c, s] of java) if (mine.get(c) !== s) problems.push(`error catalogue mismatch ${c} ${s} vs ${mine.get(c)}`);
  if (java.length !== ERRORS.length) problems.push(`error count ${ERRORS.length} vs java ${java.length}`);
}

const QS = JSON.stringify({ balance: 37450, credit_balance: 50000, debit_balance: 12550, precision: 100 }, null, 2);
const safe = s => s.replace(/</g, '\\u003c');
const out = tpl
  .replace('__ENDPOINTS__', () => safe(JSON.stringify(eps)))
  .replace('__ERRORS__', () => safe(JSON.stringify(ERRORS)))
  .replace('__QS_RESULT__', () => QS);
fs.writeFileSync(path.join(dir, 'index.html'), out);
console.log(`endpoints: ${eps.length} from ${files.length} files; size ${(out.length / 1024).toFixed(0)} KB`);
console.log(problems.length ? 'PROBLEMS:\n' + problems.join('\n') : 'no problems');
if (problems.length) process.exitCode = 1;
