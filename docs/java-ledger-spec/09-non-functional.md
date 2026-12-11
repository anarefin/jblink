# 09: Non-Functional Requirements

## 1. Configuration
- All settings are bound with `@ConfigurationProperties(prefix = "ledger")` to **records** validated with `@Validated`. Durations use `java.time.Duration` (for example `5m`) and sizes use `DataSize` (for example `5MB`).
- **Compatibility:** every Jblink `JBLINK_*` environment variable is accepted through an `EnvironmentPostProcessor` that maps the legacy names onto the properties below. A Jblink `.env` file therefore works unchanged. The native Spring names (`LEDGER_…` relaxed binding) take precedence. A `jblink.json` file is **not** supported; use YAML instead.
- **Required at start-up** (validation fails otherwise): the datasource URL and the Redis address.
- **Single-tenant:** there are no per-tenant overrides; every setting applies to the whole ledger (ADR 0005).

### 1.1 Property map (Jblink → Spring)
| Jblink env var | Spring property | Default |
|---|---|---|
| JBLINK_PROJECT_NAME | `ledger.project-name` | `ledger` |
| JBLINK_SERVER_PORT | `server.port` | 5001 |
| JBLINK_SERVER_SSL, JBLINK_SERVER_SSL_DOMAIN, JBLINK_SERVER_SSL_EMAIL, JBLINK_CERT_STORAGE_PATH | `server.ssl.*` (bundle). **ACME is not ported**; terminate TLS at ingress | off |
| JBLINK_SERVER_SECURE | `ledger.security.secure` | true (false allowed only with profile `local`) |
| JBLINK_METRICS_BEARER_TOKEN | `ledger.security.metrics-bearer-token` (metrics scrape token, 07 §8) | — |
| JBLINK_TRUSTED_PROXY_CIDRS | `ledger.security.trusted-proxy-cidrs`: addresses of the mTLS proxy (Envoy / Istio sidecar) whose `X-Forwarded-Client-Cert` header is trusted (07 §2) | — |
| *(new)* | `ledger.security.callers`: list of `{spiffe-id, roles}` mapping each caller's SPIFFE ID to its roles (07 §3) | — |
| JBLINK_TIMEZONE | The business timezone (IANA zone ID) for EOD snapshots, daily jobs, self-recon, statements and export business dates | `UTC` |
| JBLINK_SERVER_MAX_UPLOAD_SIZE_MB | `spring.servlet.multipart.max-file-size` / `max-request-size` | 256MB |
| JBLINK_SERVER_MAX_REQUEST_BODY_SIZE_MB | `ledger.http.max-request-body-size` | 5MB |
| JBLINK_UPLOAD_DOMAIN_WHITELIST | `ledger.reconciliation.upload-domain-whitelist` | [] (deny all) |
| JBLINK_UPLOAD_URL_TIMEOUT_SEC | `ledger.reconciliation.upload-url-timeout` | 30s |
| JBLINK_DATA_SOURCE_DNS | `spring.datasource.url` / `username` / `password` (parsed from a `postgres://` DSN) | **required** |
| JBLINK_DATABASE_MAX_OPEN_CONNS | `spring.datasource.hikari.maximum-pool-size` | 50 |
| JBLINK_DATABASE_MAX_IDLE_CONNS | `spring.datasource.hikari.minimum-idle` | 25 |
| JBLINK_DATABASE_CONN_MAX_LIFETIME | `spring.datasource.hikari.max-lifetime` | 30m |
| JBLINK_DATABASE_CONN_MAX_IDLE_TIME | `spring.datasource.hikari.idle-timeout` | 5m |
| JBLINK_REDIS_DNS | `spring.data.redis.url`, plus Redisson config (single, cluster when there are several addresses, `rediss://` for TLS) | **required** |
| JBLINK_REDIS_SKIP_TLS_VERIFY | `ledger.redis.skip-tls-verify` | false |
| JBLINK_REDIS_POOL_SIZE | `ledger.redis.connection-pool-size` | 100 |
| JBLINK_REDIS_MIN_IDLE_CONNS | `ledger.redis.connection-minimum-idle-size` | 20 |
| JBLINK_REDIS_CONN_MAX_IDLE_TIME | `ledger.redis.idle-connection-timeout` | 2m |
| JBLINK_TYPESENSE_DNS / JBLINK_TYPESENSE_KEY / JBLINK_TYPESENSE_BACKPRESSURE_RETRY_INTERVAL | **Removed with search** (jledger ticket 04, D-104.1); ignored | — |
| JBLINK_RATE_LIMIT_RPS / JBLINK_RATE_LIMIT_BURST | `ledger.rate-limit.rps` / `burst` | unset means unlimited (07 §7) |
| JBLINK_RATE_LIMIT_CLEANUP_INTERVAL_SEC | `ledger.rate-limit.bucket-expiry` | 3h |
| JBLINK_SLACK_WEBHOOK_URL | `ledger.notifications.slack-webhook-url` | — |
| JBLINK_TRANSACTION_BATCH_SIZE | `ledger.transaction.batch-size` (hard cap 10000) | 1000 |
| JBLINK_TRANSACTION_MAX_QUEUE_SIZE | `ledger.transaction.max-queue-size` | 1000 |
| JBLINK_TRANSACTION_MAX_WORKERS | `ledger.transaction.max-workers` | 10 |
| JBLINK_TRANSACTION_LOCK_DURATION | `ledger.transaction.lock-duration` | 5m |
| JBLINK_TRANSACTION_LOCK_WAIT_TIMEOUT | `ledger.transaction.lock-wait-timeout` | 3s |
| JBLINK_TRANSACTION_INDEX_QUEUE_PREFIX | `ledger.transaction.index-queue-prefix` | transactions |
| JBLINK_TRANSACTION_ENABLE_COALESCING | `ledger.transaction.enable-coalescing` (**honoured**, D-6) | true |
| JBLINK_TRANSACTION_ENABLE_QUEUED_CHECKS | `ledger.transaction.enable-queued-checks` (worker path only; the sync path always checks, D-14) | false |
| (new, no Jblink equivalent) | `ledger.transaction.idempotent-replay` (D-13) | true |
| JBLINK_TRANSACTION_DISABLE_BATCH_REFERENCE_CHECK | `ledger.transaction.disable-batch-reference-check` | false |
| JBLINK_TRANSACTION_HASHCHAIN_ENABLED | `ledger.transaction.hashchain.enabled` | false |
| JBLINK_TRANSACTION_HASHCHAIN_POLL_INTERVAL | `ledger.transaction.hashchain.poll-interval` | 5s |
| JBLINK_TRANSACTION_HASHCHAIN_BATCH_SIZE | `ledger.transaction.hashchain.batch-size` | 1000 |
| JBLINK_TRANSACTION_HASHCHAIN_TRAILING_DELAY | `ledger.transaction.hashchain.trailing-delay` | 30s |
| JBLINK_RECONCILIATION_DEFAULT_STRATEGY | `ledger.reconciliation.default-strategy` | one_to_one |
| JBLINK_RECONCILIATION_PROGRESS_INTERVAL | `ledger.reconciliation.progress-interval` | 100 |
| JBLINK_RECONCILIATION_MAX_RETRIES | `ledger.reconciliation.max-retries` | 3 |
| JBLINK_RECONCILIATION_RETRY_DELAY | `ledger.reconciliation.retry-delay` | 5s |
| JBLINK_QUEUE_TRANSACTION / JBLINK_QUEUE_INFLIGHT_EXPIRY / JBLINK_QUEUE_INFLIGHT_COMMIT | `ledger.queue.names.*` | `ledger:q:txn`, `ledger:q:inflight-expiry`, `ledger:q:inflight-commit` (`JBLINK_QUEUE_INDEX` removed with search, D-104.1; `JBLINK_QUEUE_WEBHOOK` with webhooks, D-103.1) |
| JBLINK_QUEUE_NUMBER_OF_QUEUES | `ledger.queue.number-of-queues` | 20 |
| JBLINK_QUEUE_ENABLE_HOT_LANE | `ledger.queue.hot-lane.enabled` | false |
| JBLINK_QUEUE_HOT_QUEUE_NAME | `ledger.queue.hot-lane.queue-name` | `ledger:q:txn:hot` |
| JBLINK_QUEUE_HOT_QUEUE_CONCURRENCY | `ledger.queue.hot-lane.concurrency` | 1 |
| JBLINK_QUEUE_HOT_PAIR_TTL | `ledger.queue.hot-lane.pair-ttl` (**Duration**, D-6) | 5m |
| JBLINK_QUEUE_HOT_PAIR_LOCK_CONTENTION_THRESHOLD | `ledger.queue.hot-lane.lock-contention-threshold` | 3 |
| JBLINK_QUEUE_REJECT_LOCK_CONTENTION_IMMEDIATELY | `ledger.queue.reject-lock-contention-immediately` | false |
| JBLINK_QUEUE_INSUFFICIENT_FUND_RETRIES | `ledger.queue.insufficient-fund-retries` | false |
| JBLINK_QUEUE_MAX_RETRY_ATTEMPTS | `ledger.queue.max-retry-attempts` | 5 |
| JBLINK_QUEUE_MONITORING_PORT | `management.server.port` (worker profile) | 5004 |
| JBLINK_QUEUE_TRANSACTION_WORKER_CONCURRENCY | `ledger.queue.inflight-workers`. Transaction partitions are always 1 consumer each (D-4) | 4 |
| JBLINK_QUEUE_ENABLE_BACKPRESSURE | `ledger.queue.backpressure.enabled` | true |
| JBLINK_QUEUE_BACKPRESSURE_MEMORY_PERCENT | `ledger.queue.backpressure.memory-percent` | 85 |
| JBLINK_QUEUE_BACKPRESSURE_MAX_PENDING_TASKS | `ledger.queue.backpressure.max-pending-tasks` | 0 (off) |
| JBLINK_QUEUE_BACKPRESSURE_CHECK_INTERVAL | `ledger.queue.backpressure.check-interval` | 500ms |
| JBLINK_TOKENIZATION_SECRET | **Removed with identities** (jledger ticket 05, D-105.1); ignored. `ledger.tenancy.at-rest-encryption-key` is gone too | — |
| JBLINK_ENABLE_OBSERVABILITY | `management.tracing.enabled` / OTLP export | false |
| JBLINK_ENABLE_TELEMETRY | **Not ported.** There is no phone-home telemetry | — |
| JBLINK_MONITORING_DSN | `management.otlp.metrics.export.url` / `management.opentelemetry.tracing.export.otlp.endpoint` | — |
| *(new)* | `ledger.outbox.poll-interval` (1s), `.batch-size` (100), `.lease` (30s), `.max-attempts` (5), `.retention` (7d) | |
| *(new)* | `ledger.recovery.interval` (30m), `.stuck-threshold` (2h), `.batch-size` (100), `.max-attempts` (3) Ticket 17 adds `.enabled` (true), `.minimum-threshold` (2m), `.sweep-interval` (1m), `.scheduled-grace` (2m), `.sweep-batch-size` (100), `.reenqueue-cooldown` (10m) and `ledger.outbox.lag-threshold` (5m, readiness `outboxLag`) | |
| *(new)* | `ledger.hot-balances.rebalance.enabled` (true), `.interval` (30s), `.skew-threshold` (0.5), `.batch-size` (100): the leader-elected shard rebalancer on worker instances (jledger 15, D-115.2) | |

## 2. Observability
- **Logging:** SLF4J and Logback, with structured JSON (`logging.structured.format.console=ecs`) in non-local profiles.
  - MDC keys: `request_id`, `principal` (the caller's SPIFFE ID, 07 §6), `transaction_id`, `trace_id`, `span_id`.
  - Never log PII, secrets, tokens or private keys. Jblink has no identity endpoints any more (D-105.1); no PII in `meta_data` (Q8): products own personal data; Jblink stores no identities.
- **Tracing:** Micrometer Tracing with an OpenTelemetry bridge and OTLP export. W3C propagation.
  - Spans: HTTP, JDBC (datasource-micrometer), Redisson, queue consume, and outbox dispatch.
  - The trace context is propagated through queue payloads using the `traceparent` field.
- **Metrics:** Micrometer, Prometheus scrape at `/metrics`, with optional OTLP push. Port Jblink's instruments (`internal/metrics/metrics.go`) with the `ledger.` prefix:

| Metric | Type | Tags |
|---|---|---|
| `ledger.transaction.total` / `.rejected.total` | counter | status, reason |
| `ledger.transaction.duration` | timer | path=queued\|direct |
| `ledger.transaction.batch.size` / `.total` | distribution / counter | |
| `ledger.queue.enqueued.total`, `ledger.queue.backpressure.rejected.total` | counter | queue |
| `ledger.queue.processing.duration`, `ledger.queue.depth` | timer / gauge | partition |
| `ledger.inflight.commit.total` / `.void.total` | counter | |
| `ledger.inflight.timer.total`, `ledger.inflight.timer.scheduled.total` | counter | action, result |
| `ledger.balance.created.total` | counter | |
| `ledger.hotpairs.contention.total`, `.lane.routed.total` | counter | |
| `ledger.worker.retries.total` | counter | reason |
| `ledger.lock.wait`, `ledger.lock.failed.total` | timer / counter | path=sync\|worker |
| `ledger.lock.release.lost.total` | counter | (a balance lock no longer held at release; 04 §2) |
| `ledger.transaction.idempotent_replay.total` | counter | outcome=replayed\|mismatch (D-13) |
| `ledger.outbox.pending`, `ledger.outbox.failed.total`, `ledger.outbox.lag` | gauge / counter / timer | event_type |
| `ledger.chain.backlog`, `.head_seq`, `.lag_seconds` | gauge | |
| `ledger.balance.shard.skew` | gauge | balance_id (hot balances only; `(max - min) / mean` of shard funds as the rebalancer last saw it; jledger 15, D-115.2) |
| `ledger.balance.rebalance.failures` | counter | (one per failed shard rebalance run; the job logs it at ERROR and moves on) |

- **Health:** Actuator `/actuator/health`, with liveness and readiness groups. Readiness includes `db`, `redis` and `outboxLag`. `/health` is aliased to it and returns `{"status":"UP"}`, or 503 `DOWN` if the database is unreachable (`cmd/server.go:180-202`).
- **Queue dashboard:** Jblink's asynqmon is replaced by Actuator endpoints `/actuator/queues` (partition depth, lease owner, retry and DLQ counts) and Grafana dashboards shipped in `ops/grafana/`.
- **Error notifications:** an optional Slack webhook (`ledger.notifications.slack-webhook-url`) for `ERROR`-level events, through a Logback appender with rate limiting.

## 3. Performance and capacity targets (initial SLOs)
> Deferred (A-13): load tests and SLO verification are out of scope for v1.
| Metric | Target |
|---|---|
| `POST /transactions` (queued), p99 latency | ≤ 50 ms at 2,000 req/s per API node |
| `POST /transactions` (`skip_queue`, uncontended), p99 | ≤ 80 ms |
| `POST /transactions` (`skip_queue`, contended: 100 concurrent callers crediting one destination balance) | No 5xx. Every request either succeeds or returns 423 within `lock-wait-timeout` + 200 ms. Successful p99 ≤ `lock-wait-timeout`. The 423 rate is reported, not capped, because it is the signal that the account should use the queued path or be sharded (11 §4) |
| Queued → APPLIED, p99 lag at steady state | ≤ 1 s |
| Queued → APPLIED, p99 lag under mixed load (sync P2P on customer balances plus queued fee legs into one fee GL) | ≤ 2 s |
| Sustained apply throughput (coalescing on, 20 partitions) | ≥ 5,000 txn/s per cluster on reference hardware |
| `GET /balances/{id}/at` with daily snapshots | ≤ 200 ms p99 |
| Availability | 99.95 % (API) |
| RPO / RTO | Postgres PITR: RPO ≤ 1 min, RTO ≤ 30 min |

Load tests with Gatling or k6 live in `perf/`, and run in CI nightly against Testcontainers or a staging environment.

## 4. Data retention and archiving
- Transactions and the journal are kept indefinitely; the ledger is the source of truth.
- Partitioning: `transactions` SHOULD be range-partitioned by `created_at` (monthly) once it exceeds about 500M rows. Design the indexes for that now, though the default for v1 is unpartitioned.
- Outbox rows are purged after `retention`. The data in Redis is ephemeral and can always be rebuilt.

## 5. Deployment
- **One artifact, two roles.** A single Spring Boot fat jar or OCI image (`bootBuildImage` or a Jib/Dockerfile on `eclipse-temurin:25-jre`), with Spring profiles:
  - `api`: HTTP, outbox relay and ENQUEUE fast path.
  - `worker`: partition consumers, inflight queues, recovery, sweeper, snapshots, hash chain and reconciliation runs.
  - Both profiles together give a single-node dev setup.
- **CLI commands**, run as an `ApplicationRunner` with `--ledger.command=<cmd>`, replacing Jblink's cobra commands:
  - `migrate` (Flyway migrate, then exit). Jblink's `migrate down` is not ported; roll forward only.
    Migrations are `V<ticket>.N`, so parallel tickets merge out of numeric order; `spring.flyway.out-of-order=true` lets a database migrated at an intermediate point apply a lower-numbered migration it missed (decision of the 26–40 final review, pinned by `MigrationOrderIT`). The 26–40 files were not renumbered.
  - `verify-chain`
  - `reindex` was removed with search (jledger ticket 04, D-104.1); the app refuses it at start-up.
- **docker-compose.yaml:** `postgres:18`, `redis:8`, `ledger-api`, `ledger-worker`, and an Envoy container that terminates mTLS on port 8443 in front of the API (07 §2; dev certificates from `scripts/dev-certs.sh`). Local development uses docker compose only. Profiles: `tracing` (Jaeger or Grafana Tempo with an OTel collector), `monitoring` (Prometheus and Grafana). A migration job runs before the API starts.
- **Kubernetes (deferred, A-13):** the Istio reference manifests for mTLS live in `deploy/istio/` (07 §2); a Helm chart in `deploy/helm/`, with separate Deployments for api and worker.
  - HPA: api scales on CPU at 70 %; worker scales on the `ledger.queue.depth` external metric.
  - `minReplicas` 2. PodDisruptionBudgets. Flyway runs as a pre-install/pre-upgrade Job.
  - Graceful shutdown: `server.shutdown=graceful`, `spring.lifecycle.timeout-per-shutdown-phase=30s`. Workers stop taking new messages, finish or requeue in-flight ones, and release their partition leases.
- **Postgres:** managed PG 18 with PITR. The `ledger_app` role is described in 02 §3.
- **Redis:** Redis 8 with persistence (AOF everysec) for queue durability, plus Sentinel or Cluster for HA. Redis loss is survivable because of the outbox, the sweeper and recovery, but it adds latency. Decided in ADR 0004: Sentinel (`spring.data.redis.sentinel.*`, three Sentinels, at least one replica), reads on the primary; `docker-compose.redis-ha.yaml` runs it locally.
