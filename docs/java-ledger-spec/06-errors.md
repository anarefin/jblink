# 06: Errors

## 1. Envelope (Jblink-compatible)
Port of `api/errors.go:140-186`.

Standard form:
```json
{ "error": "<human message>",
  "error_detail": { "code": "TXN_INSUFFICIENT_FUNDS", "message": "<human message>", "details": null } }
```
- **Legacy validation key:** when a transaction, ledger, balance or account request fails validation, the top-level key is `"errors"` instead of `"error"`, and its value is the list or map of validation messages. `error_detail` is still present.
- **Hook endpoints** use the bare form `{ "code", "message", "details", "error_detail" }`.
- **Backup endpoints** use `{ "error": {code,message,details}, "error_detail": {…} }`.
- Never leak internal messages. A `GEN_INTERNAL` error always has the message `"internal server error"`, and the cause is logged together with the request ID.

## 2. Java design (replaces message-substring classification, D-3)
```java
public sealed abstract class LedgerException extends RuntimeException
    permits ValidationException, NotFoundException, ConflictException, ... {
  public abstract ErrorCode code();          // enum, carries HttpStatus
  public Object details() { return null; }
}
public enum ErrorCode {
  GEN_MALFORMED_REQUEST(400), GEN_VALIDATION_ERROR(400), ..., ADMIN_BACKUP_FAILED(500);
  final int status;
}
```
- A single `@RestControllerAdvice LedgerExceptionHandler` maps:
  - `LedgerException` to its code.
  - `MethodArgumentNotValidException` and `ConstraintViolationException` to `<ENTITY>_VALIDATION_ERROR` or `GEN_VALIDATION_ERROR`, using the legacy `errors` key where Jblink does.
  - `HttpMessageNotReadableException` to `GEN_MALFORMED_REQUEST`.
  - `MaxUploadSizeExceededException` and request-too-large to `GEN_PAYLOAD_TOO_LARGE`.
  - `NoResourceFoundException` to `GEN_NOT_FOUND`.
  - `DataIntegrityViolationException` with SQLState 23505 on `uq_txn_reference` to `TXN_DUPLICATE_REFERENCE`. With idempotent replay on (D-13), `POST /transactions` catches this first in the service layer, re-reads the row and either replays it or throws `IdempotencyMismatchException` (`TXN_IDEMPOTENCY_MISMATCH`, a `ConflictException` subclass).
  - `ResourceLockedException` to `GEN_RESOURCE_LOCKED`, and the handler adds the `Retry-After: 1` header.
  - `OptimisticLockingFailure` to `GEN_CONFLICT`.
  - Anything else to `GEN_INTERNAL`.
- **Per-endpoint upgrades:** a controller that catches a generic `NotFoundException` re-throws it with the specific code, for example `TXN_NOT_FOUND` or `BAL_NOT_FOUND`. In practice repositories throw entity-specific exceptions directly.
- Security errors (401/403) come from Spring Security's `AuthenticationEntryPoint` and `AccessDeniedHandler`, which write the same envelope.
- Legacy codes are accepted only as **aliases**: `NOT_FOUND → GEN_NOT_FOUND`, `CONFLICT → GEN_CONFLICT`, `BAD_REQUEST`/`INVALID_INPUT → GEN_BAD_REQUEST`, `INTERNAL_SERVER_ERROR → GEN_INTERNAL`, `RATE_LIMITED → GEN_RATE_LIMITED`. They are never emitted.

## 3. Error catalogue
Port of `internal/apierror/codes.go:140-240`.

| Code | HTTP | Raised when |
|---|---|---|
| GEN_MALFORMED_REQUEST | 400 | The body cannot be parsed |
| GEN_VALIDATION_ERROR | 400 | A generic validation failure, including filter errors |
| GEN_MISSING_PARAMETER | 400 | A required query or path parameter is missing |
| GEN_BAD_REQUEST | 400 | Another bad request |
| GEN_NOT_FOUND | 404 | A generic not-found |
| GEN_CONFLICT | 409 | Optimistic lock conflict, or a pending inflight action |
| GEN_RESOURCE_LOCKED | 423 | A balance lock was not acquired within the wait timeout. Carries `Retry-After: 1`; nothing was persisted, so the request is safe to retry unchanged (04 §2) |
| GEN_PAYLOAD_TOO_LARGE | 413 | The body or upload is too large |
| GEN_RATE_LIMITED | 429 | Rate limit hit, or the async bulk concurrency cap was reached |
| GEN_INTERNAL | 500 | An unexpected error |
| AUTH_MISSING_API_KEY | 401 | No credential was sent |
| AUTH_INVALID_API_KEY | 401 | Unknown key, or bcrypt mismatch |
| AUTH_EXPIRED_API_KEY | 401 | The key is past `expires_at` |
| AUTH_MISSING_PRINCIPAL | 401 | The principal could not be resolved |
| AUTH_INVALID_BEARER_TOKEN | 401 | Bad JWT or metrics token |
| AUTH_METRICS_TOKEN_REQUIRED | 401 | `/metrics` was called without a token |
| AUTH_INSUFFICIENT_PERMISSIONS | 403 | The scope does not allow the resource and action |
| AUTH_UNKNOWN_RESOURCE | 403 | The path maps to no known resource |
| AUTH_MASTER_KEY_REQUIRED | 403 | A hook endpoint was called without master or tenant-admin rights |
| AUTH_CROSS_OWNER_ACCESS | 403 | An API key tried to manage another owner's keys |
| AUTH_SCOPE_ESCALATION | 403 | A key tried to grant scopes it does not hold |
| AUTH_METRICS_DISABLED | 403 | Secure mode is on and no metrics token is configured |
| APIKEY_NOT_FOUND | 404 | |
| APIKEY_OWNER_REQUIRED | 400 | The master key must name an `owner` |
| APIKEY_INVALID | 400 | |
| TXN_NOT_FOUND | 404 | |
| TXN_INSUFFICIENT_FUNDS | 400 | Insufficient funds, insufficient inflight funds, or **overdraft limit exceeded** |
| TXN_INVALID_AMOUNT | 400 | The amount is ≤ 0, has too many digits, or both amount fields were sent |
| TXN_PRECISION_NOT_INTEGER | 400 | |
| TXN_INVALID_DISTRIBUTION | 400 | Negative values, more than 100 %, more than the total, or multiple `left` |
| TXN_NOT_INFLIGHT | 400 | |
| TXN_COMMIT_AMOUNT_EXCEEDED | 400 | |
| TXN_INVALID_STATUS_ACTION | 400 | A bad inflight `status`, or a refund of a non-refundable status |
| TXN_BULK_EMPTY | 400 | |
| TXN_BULK_LIMIT_EXCEEDED | 400 | |
| TXN_VALIDATION_ERROR | 400 | Includes **currency mismatch (D-1)** |
| TXN_DUPLICATE_REFERENCE | 409 | Emitted when `ledger.transaction.idempotent-replay=false`, and for references outside the replay scope (03 §3.1) |
| TXN_IDEMPOTENCY_MISMATCH | 409 | **New (D-13).** The reference exists but the request fingerprint differs, or the stored row has no fingerprint. `error_detail: {transaction_id, reference}` |
| TXN_ALREADY_COMMITTED | 409 | |
| TXN_ALREADY_VOIDED | 409 | |
| TXN_ALREADY_REFUNDED | 409 | |
| TXN_ALREADY_REVERSED | 409 | **New (D-106).** The transaction already has its reversal or its refund |
| BAL_NOT_FOUND | 404 | |
| BAL_HISTORY_NOT_FOUND | 404 | |
| BAL_MONITOR_NOT_FOUND | 404 | |
| BAL_INVALID_TIMESTAMP | 400 | |
| BAL_VALIDATION_ERROR | 400 | |
| LGR_NOT_FOUND | 404 | |
| LGR_DUPLICATE | 409 | |
| ACC_NOT_FOUND | 404 | |
| ACC_DUPLICATE | 409 | |
| ACC_GENERATION_FAILED | 500 | The external account-number generator failed |
| IDT_NOT_FOUND | 404 | |
| IDT_VALIDATION_ERROR | 400 | |
| IDT_FIELD_NOT_TOKENIZABLE | 400 | |
| IDT_FIELD_NOT_TOKENIZED | 400 | |
| IDT_FIELD_NOT_FOUND | 400 | |
| IDT_FIELD_ALREADY_TOKENIZED | 409 | |
| IDT_TOKENIZATION_DISABLED | 403 | No tokenization key is configured for the tenant |
| RECON_NOT_FOUND | 404 | |
| RECON_RULE_NOT_FOUND | 404 | |
| RECON_UPLOAD_FAILED | 400 | |
| RECON_UPLOAD_URL_INVALID | 400 | |
| RECON_UPLOAD_HOST_NOT_ALLOWED | 400 | Blocked by the SSRF whitelist |
| RECON_RULE_INVALID | 400 | |
| RECON_MATCHING_RULES_REQUIRED | 400 | |
| RECON_EXTERNAL_TXNS_REQUIRED | 400 | |
| RECON_UPLOAD_PROCESSING_FAILED | 500 | |
| RECON_START_FAILED | 500 | |
| META_ENTITY_NOT_FOUND | 404 | |
| META_UNSUPPORTED_ENTITY | 400 | |
| META_INVALID_ENTITY_ID | 400 | |
| HOOK_NOT_FOUND | 404 | |
| HOOK_INVALID | 400 | |
| HOOK_OPERATION_FAILED | 500 | |
| QUEUE_BACKPRESSURE | 503 | |
| SRCH_QUERY_INVALID | 400 | |
| SRCH_FAILED | 500 | |
| SRCH_REINDEX_IN_PROGRESS | 409 | |
| SRCH_REINDEX_NOT_STARTED | 404 | |
| ADMIN_BACKUP_FAILED | 500 | |
| TENANT_NOT_FOUND *(new)* | 404 | Platform admin API only |
| TENANT_SUSPENDED *(new)* | 403 | Any call by a suspended tenant |

## 4. Message compatibility
Jblink clients sometimes match on message text. Keep Jblink's messages for these cases:
- `"insufficient funds in source balance"`
- `"transaction exceeds overdraft limit"`
- `"reference <ref> has already been used"`
- `"cannot commit more than <remaining>"`
- `"Transaction already committed"`
- `"transaction <id> has already been refunded"`
- `"transaction is not in inflight status"`
