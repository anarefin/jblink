# 35: Reconciliation upload (file and URL with SSRF guard) and matching rules

**What to build:** An API consumer can upload an external statement (CSV or JSON) as a multipart file, or point the ledger at a URL to fetch it from, and get back an `upload_id` and the number of records stored. URL uploads only reach whitelisted public hosts. The consumer can also create, update and delete matching rules that later reconciliation runs will use. Running reconciliations is ticket 36.

**Blocked by:** 11: Transaction get/list/filter and metadata updates

**Status:** ready-for-agent

- [ ] WHEN a client sends `POST /reconciliation/upload` as multipart with `file` and `source` THE SYSTEM SHALL parse CSV (columns `amount, currency, reference, description, date` required) or JSON (an array of the same objects), store every row as an external transaction under a new `upload_…` id with batched inserts of 1000, and return 200 `{upload_id, record_count, source}` (08 §5.1, 05 §11).
- [ ] WHEN the file is missing required columns, or a row cannot be parsed THE SYSTEM SHALL return 400 `RECON_UPLOAD_FAILED` and store none of the upload's rows; WHEN storage fails unexpectedly THE SYSTEM SHALL return 500 `RECON_UPLOAD_PROCESSING_FAILED` (06 §3).
- [ ] WHEN a multipart upload exceeds `max-upload-size` (256 MB) THE SYSTEM SHALL return 413 `GEN_PAYLOAD_TOO_LARGE` (05 API-8).
- [ ] WHEN a client sends `{url, source}` as form or JSON THE SYSTEM SHALL fetch the file streamed, with `ledger.reconciliation.upload-url-timeout` (30s), and process it like a file upload; a malformed URL SHALL give 400 `RECON_UPLOAD_URL_INVALID` (08 §5.1, 07 §10).
- [ ] WHEN the URL host is not in `ledger.reconciliation.upload-domain-whitelist` (an empty list denies everything), or resolves to a private, loopback or link-local address, or any redirect hop fails the same checks THE SYSTEM SHALL refuse the fetch with 400 `RECON_UPLOAD_HOST_NOT_ALLOWED` (07 §10).
- [ ] WHEN a client sends `POST /reconciliation/matching-rules` with `{name, description, criteria:[{field, operator, value, pattern, allowable_drift}]}` THE SYSTEM SHALL validate that the name is present, there is at least one criterion, `field ∈ {amount, date, description, reference, currency}`, `operator ∈ {equals, greater_than, less_than, contains}` and the drift is valid for the field (amount: fraction 0–1; date: seconds; contains: similarity percentage), and return 201 MatchingRule, or 400 `RECON_RULE_INVALID` (08 §5.2, 05 §11).
- [ ] WHEN a client sends `PUT /reconciliation/matching-rules/{id}` THE SYSTEM SHALL apply the same validation and return 200 MatchingRule with `updated_at` advanced; `DELETE` SHALL return 200 `{message:"Matching rule deleted successfully"}`; an unknown id in the caller's tenant SHALL return 404 `RECON_RULE_NOT_FOUND` (05 §11, 06 §3).
- [ ] All endpoints SHALL require the `reconciliation` scope (`write` for upload and rule changes) and operate only on the caller's tenant (07 §5).
- [ ] Tests: SSRF guard unit tests (non-whitelisted host, DNS name resolving to 127.0.0.1/10.x/169.254.x, whitelisted host redirecting to a private address) (10 §4 security); CSV and JSON upload integration tests including a 1000+ row file; port Blnk's `api/reconciliation_api` upload and rule-validation scenarios.
- [ ] Definition of done (10 §6) met: RLS isolation test for any new table, metrics/logs without PII, spec/OpenAPI updated if the API changed.
