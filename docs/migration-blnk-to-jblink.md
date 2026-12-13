# Migrating from Blnk to Jblink

Audience: teams moving a client, SDK or deployment from Blnk (the open-source Go ledger) to Jblink (this Java service).

Jblink keeps Blnk's HTTP API: the same unversioned paths, snake_case JSON, error codes and error envelope (decision A-2 in `docs/java-ledger-spec/00-index.md`). The differences fall into three groups, plus a few deliberate behaviour changes listed at the end:

1. **Renames and authentication.** Environment variables and one metadata key carry `jblink` names. There are no Blnk aliases. Jblink has no API-key header at all: every caller is identified by mutual TLS (mTLS), so an unchanged Blnk client is refused (ADR 0005).
2. **Removed features.** Routes for removed features return 404 `GEN_NOT_FOUND`.
3. **Kept drift.** Places where Jblink already behaved differently from Blnk and keeps doing so. Each one has a deviation number (D-n) in `00-index.md` §4.

Every release also lists its changes in [CHANGELOG.md](../CHANGELOG.md).

## Rename table

| Blnk | Jblink | Where |
|---|---|---|
| `X-Blnk-Key: <secret>` | No header. The caller presents an mTLS client certificate whose SPIFFE ID is mapped to roles (see below) | Connection |
| `meta_data.BLNK_GENERATED_BY` | `meta_data.JBLINK_GENERATED_BY` | Record metadata |
| `BLNK_*` environment variables | `JBLINK_*`, for example `BLNK_SERVER_SECRET_KEY` → `JBLINK_SERVER_SECRET_KEY`, `BLNK_DATA_SOURCE_DNS` → `JBLINK_DATA_SOURCE_DNS`, `BLNK_REDIS_DNS` → `JBLINK_REDIS_DNS` | Deployment |
| `blnk.json` config file | `application.yml` with Spring profiles, overridden by `JBLINK_*` variables | Deployment |

`JblinkEnvironmentPostProcessor` maps the supported `JBLINK_*` variables onto Spring properties. A variable that has no mapping is ignored.

## Authentication: mTLS instead of a secret header (ADR 0005)

Jblink is single-tenant (one ledger per deployment) and accepts only callers it can identify by mTLS. In mTLS (mutual TLS) both sides of the connection show a certificate, so the ledger knows cryptographically which service is calling. Each service's certificate carries a SPIFFE ID, a URI name such as `spiffe://jblink.local/gateway`. A proxy in front of the app (Istio's Envoy sidecar in production, an Envoy container on port 8443 locally) checks the certificate and passes it on in the `X-Forwarded-Client-Cert` (XFCC) header; the app reads the SPIFFE ID from it and looks up the caller's roles in `ledger.security.callers`.

| Role | Allows |
|---|---|
| `poster` | Create, commit, void and reverse transactions, including inflight and bulk |
| `reader` | Every `GET` and read query, including `GET /events` |
| `ops_recon` | Reconciliation and matching rules |
| `admin` | Everything, including `/admin/**` (verify-chain, exports, self-recon) |

No client certificate, or one that reaches the app from an untrusted address (`JBLINK_TRUSTED_PROXY_CIDRS`), is 401 `AUTH_MISSING_PRINCIPAL`. A SPIFFE ID that is not configured, or lacks the role, is 403 `AUTH_INSUFFICIENT_PERMISSIONS`. Locally, make dev certificates with `scripts/dev-certs.sh` and call (file names may differ in your checkout):

```bash
curl --cert dev-certs/gateway.pem --key dev-certs/gateway-key.pem --cacert dev-certs/ca.pem https://localhost:8443/ledgers
```

## Removed features

Each removal ticket adds one row here.

| Feature | Blnk routes or settings | What to use instead |
|---|---|---|
| Typesense search (D-104.1) | `POST /search/:collection`, `POST /multi-search`, `POST`/`GET /search/reindex`, `BLNK_TYPESENSE_*` settings, the `typesense` service | `GET /<resource>?<field>_<op>=…` and `POST /<resource>/filter` on ledgers, balances and transactions. Index the event stream in your own search engine if you need full text |
| Accounts (D-104.2) | `POST /accounts`, `GET /accounts`, `GET /accounts/:id`, `POST /accounts/filter`, `GET /mocked-account`, `account_number_generation` | Keep bank-account details in the balance's `meta_data` (for example `bank_name`, `account_number`) and filter on them |
| Backup API (D-102.1) | `GET /backup`, `GET /backup-s3`; `BLNK_BACKUP_DIR`, S3 / AWS settings | Back up with your database platform: managed PostgreSQL point-in-time recovery, or `pg_dump` run by the operator |
| Fund lineage (D-102.2) | `GET /balances/{id}/lineage`, `GET /transactions/{id}/lineage`; `track_fund_lineage` and `allocation_strategy` on `POST /balances`; `meta_data.BLNK_LINEAGE_PROVIDER` | Track funding sources in your product, for example one balance per provider or your own `meta_data` keys. Sending either balance field now fails with 400 `BAL_VALIDATION_ERROR` |
| Webhooks (D-103.1) | Webhook URL and secret; `X-Blnk-Signature` deliveries | Poll the resource, for example `GET /transactions/reference/<reference>_q` for a queued transaction. Or read the `ledger_events` pull feed: `GET /events?after=<cursor>` (D-110.1) |
| Hooks (D-103.2) | `POST/GET/PUT/DELETE /hooks` | None. Run checks before you call Jblink. `/hooks` answers 404 `GEN_NOT_FOUND` to every caller |
| Identities, tokenization and KMS (D-105.1) | `POST/GET /identities`, `GET/PUT/DELETE /identities/:id`, `POST /identities/filter`, `GET /identities/:id/tokenized-fields`, `POST /identities/:id/tokenize[/:field]`, `GET /identities/:id/detokenize/:field`, `POST /identities/:id/detokenize`, `PUT /balances/:id/identity`; `identity_id` on balances; `BLNK_TOKENIZATION_SECRET` | Keep people and their personal data in your product and map them to Jblink balance IDs there. **Do not put PII in `meta_data`** (Q8): names, phone numbers, emails, national IDs and addresses stay in your product; `meta_data` holds only references such as your own customer ID. The routes answer 404 `GEN_NOT_FOUND`; `identity_id` on `POST /balances` fails with 400 `BAL_VALIDATION_ERROR` and is no longer returned; `idt_` IDs on `POST /{id}/metadata` get 400 `META_UNSUPPORTED_ENTITY` |
| Slack appender, Blnk Cloud DSN, built-in SSL and telemetry (D-109.2) | `BLNK_SLACK_WEBHOOK_URL`, `BLNK_CLOUD_DSN`, `BLNK_SERVER_SSL`, `BLNK_SERVER_SSL_DOMAIN`, `BLNK_SERVER_SSL_EMAIL`, `BLNK_CERT_STORAGE_PATH`, `BLNK_REDIS_SKIP_TLS_VERIFY`, `BLNK_ENABLE_TELEMETRY` | Nothing reads the `JBLINK_*` forms; if one is set Jblink logs one WARN at start-up and ignores it. Send logs and metrics with `JBLINK_MONITORING_DSN` (OTLP), terminate TLS at your load balancer or ingress, and set Redis TLS with `spring.data.redis.ssl.*` |

## Kept drift

Jblink keeps these differences from Blnk (jledger spec Q2). Update a client that depends on the Blnk behaviour.

| D-n | Area | Blnk | Jblink |
|---|---|---|---|
| D-16 | Unknown query parameters | Ignored | 400 `GEN_VALIDATION_ERROR` for any parameter that is neither reserved nor `<field>_<op>`. For example `?foo=bar` fails |
| D-17 | `limit` above 100 | Quietly reset to 20 | 400 "Invalid limit value" |
| D-18 | Legacy `errors` key | One flat string; bulk items read `transactions[i]: msg` | A map of field to message, also copied into `error_detail.details`; bulk keys look like `transactions[i].<field>` |
| D-19 | `error_detail.details` | Left out when empty | Always present, `null` when empty |
| D-20 | Amount and distribution validation codes | `TXN_VALIDATION_ERROR` | `TXN_INVALID_AMOUNT` for a bad amount, `TXN_INVALID_DISTRIBUTION` for a bad split distribution |
| D-21 | `bulk_…` IDs on `POST /{id}/metadata` | Treated as transactions | 400 `META_UNSUPPORTED_ENTITY`; only `txn`, `ldg` and `bln` IDs are accepted (`idt` went with identities, D-105.1) |
| D-22 | Detokenize permission | `GET …/detokenize/{field}` needs `identities:read` | Gone: identities and tokenization were removed (D-105.1), so there is no detokenize route |

## Other behaviour changes

| D-n | Area | Blnk | Jblink |
|---|---|---|---|
| D-23 | Unset dates (jledger Q17) | Sent as Go's zero time `0001-01-01T00:00:00Z` | Left out of every response. A set date is unchanged (RFC 3339, UTC, `Z`). Check whether the field is present, not whether it equals the zero time |
| D-106 | Corrections (jledger Q4) | Refund only; rows can be deleted by the database role | Money rows are append-only in PostgreSQL. Correct a transaction with `POST /transactions/{id}/reverse` (linked reversal, once; 409 `TXN_ALREADY_REVERSED`). Refunds still work, but a transaction is corrected once, by either |
| D-106b | Metadata history (jledger Q4) | `meta_data` overwritten in place | Every change is kept; read it with `GET /{ledgers\|balances\|transactions}/{id}/metadata/history` |
| D-110.1 | Events (jledger Q13) | Pushed as signed webhooks; nothing kept after delivery | Pulled: `GET /events?after=<cursor>&limit=&type=` (role `reader`) returns the ledger's immutable event log in `seq` order (gap-free, commit order) with `next_cursor`. Event names are Blnk's (`transaction.applied`, …); `payload.data` of a transaction event is the transaction as committed |
| D-113.1 | Events on Kafka (jledger Q13) | None: webhooks only | Optional `cdc` compose profile: Debezium streams every event to Kafka topic `jblink.events`, one topic for the whole ledger, keyed by event id, header `id` = `event_id`. Delivery is at least once, so they dedupe on `event_id`. `GET /events` stays the source of truth |
| D-113.2 | PostgreSQL WAL (jledger Q13) | — | Compose runs PostgreSQL with `wal_level=logical`. Migration V113.1 creates the publication `jblink_cdc_events` (inserts into `ledger_events`, via the partition root) and the role `jblink_cdc` if missing (without login; the compose init script creates it with `LOGIN REPLICATION`). Other deployments that want CDC set `wal_level=logical` and grant the role themselves |
| D-111.1 | Event payloads (jledger Q13) | Each webhook body is ad hoc (ids and a few fields) | Every event in `GET /events` has `payload.data`, the aggregate as committed (transaction, inflight child, REJECTED copy, ledger, balance, bulk batch, monitor plus balance snapshot); names unchanged. See `docs/events.md` |
| D-107 | Database final guard (jledger Q7) | Funds, overdraft and once-only delivery are checked in application code only | Postgres also refuses a balance update below its floor (0, or `-overdraft_limit`), a duplicate `reference` and a stream message posted twice. A refusal looks like the usual `TXN_INSUFFICIENT_FUNDS` / duplicate-reference response, so clients see no new error. New gauge `ledger.chain.verify_status` (1 OK, 0 mismatch) from the scheduled chain verification |
| D-115 | Hot accounts (jledger Q12, ticket 15) | No sharding | An existing balance can be made hot with `POST /balances/{id}/shard` (role `admin`; 409 `BAL_ALREADY_HOT` / `BAL_HAS_INFLIGHT`). The rebalancer's internal transfers (`internal.rebalance.*`, source = destination) are hidden from `GET /transactions` unless a `reference` filter names them; a hot balance's `credit_balance` and `debit_balance` each rise by the amounts it moves, `balance` does not change |
| D-112.1 | Self-reconciliation (jledger Q16) | None | Workers recompute every balance from its transactions daily (`JBLINK_SELF_RECON_CRON`, default `0 30 0 * * *` in `JBLINK_TIMEZONE`) and write `ledger.self_recon.completed` or `ledger.self_recon.drift` to `GET /events`; `POST /admin/self-recon/run` runs it on demand (role `admin`) |
| D-109.1 | Business timezone (jledger Q11) | None; daily work follows the server clock | One setting for the whole ledger, `JBLINK_TIMEZONE`, an IANA zone ID (default `UTC`; for example `Asia/Dhaka`). EOD snapshots, daily jobs, self-reconciliation, statements and export business dates use it for the day boundary; API timestamps stay UTC (ADR 0005) |
| D-117.1 | End of day (jledger Q11, ticket 17) | One UTC snapshot job, no integrity check | `ledger.snapshots.cron` is read in `JBLINK_TIMEZONE`; its latest fire closes the local business day before it. EOD snapshots carry `business_date`, are append-only, and are followed by an integrity check (balances sum to zero per currency, hash chain verified) stored in `eod_runs` and emitted as `ledger.eod.completed` / `ledger.eod.integrity_failed` |
| D-117.2 | Bulk export (jledger Q11, ticket 17) | None (the backup API is removed) | `POST /admin/exports {from, to, kinds}` (role `admin`) streams CSV of transactions and/or balance snapshots to MinIO/S3 and returns `export_id`; `GET /admin/exports/{id}` gives status, object keys and row counts. Retention: at least 7 years, no deletes, monthly partitions (`docs/retention-policy.md`) |
| D-118.1 | Alerting (jledger Q9, ticket 18) | None shipped | `ops/prometheus/alerts.yml`: SelfReconDrift, ChainVerifyFailed, EodIntegrityFailed, DlqGrowing, QueueLagHigh, DelayedQueueLagHigh, OutboxLagHigh, CdcLagHigh, CdcSlotInactive, SyncP99AboveSlo (150 ms), QueuedP99AboveSlo (2 s), LedgerScrapeDown, each with a summary and a runbook, tested by `alerts.test.yml` (`promtool test rules`) |
| D-118.2 | Metrics for dashboards (jledger Q9, ticket 18) | — | New: `ledger.queue.end_to_end.duration` (acceptance to apply), `ledger.queue.dlq.size`, `ledger.eod.runs{outcome}`, `ledger.cdc.slot.lag` (bytes) and `ledger.cdc.slot.active` (NaN without a slot). `ledger.transaction.duration` and the end-to-end timer publish histogram buckets with one at each SLO. The self-recon and EOD counters are registered at zero so a first failure is an increase |
| D-118.3 | Alert routing (jledger Q9, ticket 18) | — | Compose profile `monitoring` adds Alertmanager (:9093) routing every alert to the `alert-log` webhook receiver, which prints notifications; replace the receiver for production. Grafana provisions `ops/grafana/dashboards` |
