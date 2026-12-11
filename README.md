# Jblink ledger

A Java 25 / Spring Boot 4 port of the Jblink ledger. The specification lives in
[`docs/java-ledger-spec/`](docs/java-ledger-spec/00-index.md), the decisions in [`docs/adr/`](docs/adr/)
and the vocabulary in [`GLOSSARY.md`](GLOSSARY.md).

Usage patterns built on existing endpoints, each with a runnable Postman scenario (folder 20):

- [Clearing-batch pattern](docs/clearing-batch-pattern.md): salary and disbursement runs that debit
  the source once per chunk into `@clearing-<run>`, then fan out with bulk.
- [FX paired legs](docs/fx-paired-legs.md): a currency conversion as an atomic bulk of two
  single-currency legs through `@fx-<CCY>` position balances. The engine does no conversion.

[Hot balances](docs/hot-balances.md): `POST /balances` with `hot: {shard_count}` for fee pools and
merchants that take many postings at once (Postman folder 21). `POST /balances/{id}/shard` makes
an existing balance hot; a leader-elected rebalancer keeps its shards level.

## Run it on a laptop

Step-by-step guide with a seeding Postman collection for every endpoint:
[`docs/run-and-test-guide.html`](docs/run-and-test-guide.html) (collection in [`docs/postman/`](docs/postman/)).

API tests (Newman, happy path plus negative cases for every endpoint), see [`api-tests/`](api-tests/README.md):

```sh
./gradlew apiTestStack apiTest           # start docker compose, run every folder
./gradlew apiTest -PapiFolder=07         # one API folder (+ the folders it depends on)
```

Reports: `build/reports/newman/` (HTML and JUnit).

Prerequisites: Docker with Compose v2. No local JDK is needed, because the image builds the jar.

```sh
docker compose up --build            # postgres:18.7, redis:8.12, MinIO, ledger app
```

What starts (`docker-compose.yaml`):

| Service | Purpose |
|---|---|
| `postgres` | PostgreSQL 18.7. On first start, `ops/postgres/init/01-ledger-owner.sh` creates the `ledger_owner` role |
| `redis` | Redis 8.12 with AOF (`appendfsync everysec`) for queue durability |
| `minio` | S3-compatible object store, kept for the planned bulk export (the backup API is removed). Console on :9001 |
| `frontend` | Test console UI on :3001, only under the `ui` profile (see below) |
| `kafka`, `debezium` | Kafka (KRaft) on localhost:29092 and Debezium Server, only under the `cdc` profile (see below) |
| `ledger` | The API and the workers (`SPRING_PROFILES_ACTIVE=api,worker`) on port 5001. With `LEDGER_MIGRATE_ON_STARTUP=true` it applies the Flyway migrations as `ledger_owner` at start-up, then serves as `ledger_app` |

Check it:

```sh
curl localhost:5001/          # "server running..."
curl localhost:5001/health    # {"status":"UP"}, or 503 {"status":"DOWN"} if the database is unreachable
```

### Test console UI (frontend/)

A Next.js 16 web console for exploring and testing every endpoint without prior ledger knowledge:
guided "Getting started" checklist, step-by-step tutorials, one page per feature with friendly forms,
a one-click **Seed demo data**, and all 250 happy/unhappy scenarios from the Postman collection
runnable in the browser with pass/fail and plain-English error explanations.

```sh
docker compose --profile ui up -d --build   # backend + console → http://localhost:3001
docker compose up -d                        # backend only (unchanged)
```

Local development against a running backend (Node 20.9+):

```sh
cd frontend
cp .env.example .env.local   # docker-compose defaults; adjust if you changed the keys
npm install
npm run dev -- -p 3001       # http://localhost:3001
npm run gen                  # regenerate scenarios from docs/postman + endpoints from openapi/
npm run gen:openapi          # refresh the OpenAPI snapshot from a running backend
npm run e2e                  # Playwright smoke test: seed + run every scenario (stack must be up)
```

The browser never talks to the backend directly (CORS is off there): it calls the console's
`/api/jblink/**` proxy, which attaches the real `X-Jblink-Key` / `X-Platform-Key` from server-side
environment variables (`JBLINK_API_URL`, `JBLINK_PLATFORM_KEY`, `JBLINK_DEFAULT_SECRET`,
`JBLINK_METRICS_TOKEN`). Port 3000 is left to Grafana.

### Redis high availability (ADR 0004)

By default there is one Redis. If it stops, no money is lost (Postgres is the record, and the
sweeper sends queued work again), but queued transactions wait until Redis is back. To try failover
locally, add the HA override. It starts a replica of Redis and three Sentinels, which promote the
replica when the primary is down, and points the ledger at the Sentinels:

```sh
docker compose -f docker-compose.yaml -f docker-compose.redis-ha.yaml up -d --build
redis-cli -p 26379 sentinel get-master-addr-by-name jblink-redis   # which Redis is primary: "redis"
```

Failover drill:

1. Run some transactions: `cd api-tests && node run.mjs --folder 05,06,07`.
2. Stop the primary: `docker compose -f docker-compose.yaml -f docker-compose.redis-ha.yaml stop redis`.
3. About 5 to 10 seconds later the Sentinel query above answers `redis-replica`, the new primary.
   `curl localhost:5001/actuator/health/readiness` stays `UP`; the app follows on its own.
4. Run the transactions again; they pass.
5. `docker compose -f docker-compose.yaml -f docker-compose.redis-ha.yaml start redis`. The old
   primary comes back as a replica of the new one (`redis-cli info replication` shows `role:slave`).

In other environments, set `SPRING_DATA_REDIS_SENTINEL_MASTER` (the name the Sentinels monitor) and
`SPRING_DATA_REDIS_SENTINEL_NODES` (comma-separated `host:port` of the Sentinels). Those win over
`SPRING_DATA_REDIS_URL`. Run two or more replicas before turning on `min-replicas-to-write`; ADR
0004 explains why.

### Observability (09 §2, §5)

```sh
curl -H "Authorization: Bearer ledger_metrics_dev_token" localhost:5001/metrics  # Prometheus scrape
curl localhost:5001/actuator/health/readiness   # db, redis, outboxLag
JBLINK_ENABLE_OBSERVABILITY=true docker compose --profile tracing up -d  # Jaeger UI on :16686
docker compose --profile monitoring up -d       # Prometheus :9090, Alertmanager :9093, Grafana :3000
```

- Monitoring (jledger 18): Grafana provisions the *Jblink ledger health* dashboard
  (`ops/grafana/dashboards`): TPS, p99 (sync and queued end to end), queue lag, DLQ size, outbox and
  CDC lag, lock contention, shard skew, self-recon drift, chain verify and EOD integrity. Prometheus
  evaluates `ops/prometheus/alerts.yml` (tested by `alerts.test.yml` with `promtool test rules`) and
  sends alerts to Alertmanager, which posts them to the `alert-log` demo receiver
  (`docker compose logs -f alert-log`). The laptop demo (traffic, dashboards, an alert, EOD, export
  to MinIO) is in docs/run-and-test-guide.html, "Operability demo".

- `/metrics` (alias of `/actuator/prometheus`) needs `ledger.security.metrics-bearer-token`
  (`JBLINK_METRICS_BEARER_TOKEN`). Without one, secure mode answers 403 `AUTH_METRICS_DISABLED`.
- Metric names start with `ledger.`; build them with `LedgerMetrics` (`ledger-service`). The `tenant`
  tag is dropped unless `ledger.metrics.tenant-tag-enabled=true`.
- Spans (HTTP, JDBC) are always created with W3C propagation. `JBLINK_ENABLE_OBSERVABILITY`
  (`management.tracing.export.otlp.enabled`) exports them over OTLP/HTTP to `JBLINK_MONITORING_DSN`
  (a base URL; `/v1/traces` is appended).
- Outside profile `local`, logs are ECS JSON with the MDC keys `request_id`, `tenant_id`,
  `principal`, `trace_id` and `span_id`. Never log credentials or PII. Jblink stores no people (D-105.1): products own PII and keep it out of `meta_data`.

### Events on Kafka (jledger 13, D-113.1)

```sh
docker compose --profile cdc up -d --build   # adds Kafka (KRaft) and Debezium Server
docker compose exec kafka /opt/kafka/bin/kafka-console-consumer.sh --bootstrap-server localhost:9092 \
  --topic jblink.events --from-beginning --property print.key=true --property print.headers=true
docker compose --profile cdc down -v         # stop it and delete its data
```

Debezium's Outbox Event Router sends every `ledger_events` row to topic `jblink.events`: key
`tenant_id`, value the event payload, header `id` the `event_id`. Debezium's role `jblink_cdc`
bypasses RLS, so the topic holds all tenants: consumers must filter on `tenant_id` and dedupe on
`event_id` (delivery is at least once). See [docs/cdc.md](docs/cdc.md).

The credentials in the compose file are **laptop-only defaults**: never use them anywhere else.
The Postgres, Redis and MinIO ports are bound to loopback (`127.0.0.1`) only, and only
the app port 5001 is published on all interfaces. Override the defaults through environment
variables or a git-ignored `.env` file: `POSTGRES_PASSWORD`, `LEDGER_OWNER_PASSWORD`, `LEDGER_DB_APP_PASSWORD`,
`LEDGER_DB_ADMIN_PASSWORD`, `MINIO_ROOT_USER`, `MINIO_ROOT_PASSWORD`, `JBLINK_CDC_PASSWORD`.
`docker compose down -v` deletes the volumes. Do this after changing `LEDGER_OWNER_PASSWORD`,
because the init script only runs on an empty data directory, and if start-up fails with a Flyway
checksum mismatch on a database migrated by an older build.

## Configuration

Settings bind to validated records under the `ledger` prefix (09 §1). The defaults are in
`ledger-app/src/main/resources/application.yml`: `server.port` is 5001 and virtual threads are on.

The app does not start without these two settings, and fails with a configuration validation
error if either is missing:

| Setting | Native name | Jblink name |
|---|---|---|
| Datasource URL | `SPRING_DATASOURCE_URL` (plus `_USERNAME`, `_PASSWORD`) | `JBLINK_DATA_SOURCE_DNS` (a `postgres://user:pass@host:port/db` DSN) |
| Redis address | `SPRING_DATA_REDIS_URL`, or `SPRING_DATA_REDIS_SENTINEL_MASTER` with `SPRING_DATA_REDIS_SENTINEL_NODES` for Sentinel failover | `JBLINK_REDIS_DNS` (`host:port`, a `redis://`/`rediss://` URL, or a comma-separated cluster list) |

A Jblink `.env` file works unchanged. `JBLINK_SERVER_PORT`, `JBLINK_DATA_SOURCE_DNS`, `JBLINK_REDIS_DNS`,
`JBLINK_SERVER_MAX_REQUEST_BODY_SIZE_MB` (`ledger.http.max-request-body-size`, default 5MB) and
`JBLINK_SERVER_MAX_UPLOAD_SIZE_MB` (`spring.servlet.multipart.max-file-size` / `max-request-size`,
default 256MB) are mapped today, and later tickets add the rest of the 09 §1.1 table. Native names (`SERVER_PORT`,
`SPRING_…`, `LEDGER_…`) take precedence over `JBLINK_*`, and both take precedence over
`application.yml`.

Pool, queue and default-tenant variables (jledger 09). Durations are Go style (`90s`, `5m`, `1h30m`;
a bare number is seconds); a malformed value fails start-up naming the variable:

| Variable | Spring property | Default |
|---|---|---|
| `JBLINK_DEFAULT_TENANT_NAME` | `ledger.tenancy.bootstrap.name` | `default` |
| `JBLINK_DEFAULT_TENANT_TIMEZONE` | `ledger.tenancy.bootstrap.timezone` (IANA zone ID; invalid fails start-up) | `Asia/Dhaka` |
| `JBLINK_DATABASE_MAX_OPEN_CONNS` | `spring.datasource.hikari.maximum-pool-size` | 50 |
| `JBLINK_DATABASE_MAX_IDLE_CONNS` | `spring.datasource.hikari.minimum-idle` | 25 |
| `JBLINK_DATABASE_CONN_MAX_LIFETIME` | `spring.datasource.hikari.max-lifetime` | 30m |
| `JBLINK_DATABASE_CONN_MAX_IDLE_TIME` | `spring.datasource.hikari.idle-timeout` | 5m |
| `JBLINK_DATABASE_CONNECTION_TIMEOUT` | `spring.datasource.hikari.connection-timeout` | 30s |
| `JBLINK_REDIS_POOL_SIZE` | `ledger.redis.pool.size` (Redisson; the primary's pool under Sentinel/cluster) | Redisson's (64) |
| `JBLINK_REDIS_MIN_IDLE_CONNS` | `ledger.redis.pool.min-idle` | Redisson's (24) |
| `JBLINK_REDIS_CONN_MAX_IDLE_TIME` | `ledger.redis.pool.idle-timeout` (keep below any proxy idle timeout) | Redisson's (10s) |
| `JBLINK_QUEUE_NUMBER_OF_QUEUES` | `ledger.queue.number-of-queues` (drain the queues before changing it) | 20 |
| `JBLINK_QUEUE_TRANSACTION_WORKER_CONCURRENCY` | `ledger.queue.inflight-workers` | 4 |
| `JBLINK_QUEUE_MAX_RETRY_ATTEMPTS` | `ledger.queue.max-retry-attempts` | 5 |
| `JBLINK_QUEUE_INSUFFICIENT_FUND_RETRIES` | `ledger.queue.insufficient-fund-retries` | false |
| `JBLINK_QUEUE_REJECT_LOCK_CONTENTION_IMMEDIATELY` | `ledger.queue.reject-lock-contention-immediately` | false |
| `JBLINK_QUEUE_WORKER_ENABLED` | `ledger.queue.worker.enabled` (also on under profile `worker`) | false |
| `JBLINK_QUEUE_WORKER_VISIBILITY_TIMEOUT` | `ledger.queue.worker.visibility-timeout` | 30s |
| `JBLINK_QUEUE_DELAYED_BATCH_SIZE` | `ledger.queue.delayed.batch-size` | 500 |
| `JBLINK_QUEUE_MONITOR_CONCURRENCY` | `ledger.queue.monitor.concurrency` | 32 |
| `JBLINK_OUTBOX_BATCH_SIZE` | `ledger.outbox.batch-size` | 100 |
| `JBLINK_RECONCILIATION_WORKERS` | `ledger.reconciliation.workers` | 4 |
| `JBLINK_TRANSACTION_HASHCHAIN_VERIFY_INTERVAL` | `ledger.transaction.hashchain.verify-interval` (0 = every tick) | 1h |
| `JBLINK_SELF_RECON_CRON` | `ledger.self-recon.cron`: daily self-reconciliation, six-field Spring cron read in each tenant's timezone. Demos: `"0 * * * * *"` (every minute) | `0 30 0 * * *` |
| `JBLINK_SELF_RECON_ENABLED` | `ledger.self-recon.enabled` (worker instances only; `POST /admin/self-recon/run` works either way) | true |
| `JBLINK_SELF_RECON_TICK` | `ledger.self-recon.tick`: how often a worker checks whether the cron fired | 15s |
| `JBLINK_SNAPSHOTS_CRON` | `ledger.snapshots.cron`: per-tenant end of day (EOD snapshots and integrity check, D-117.1), six-field Spring cron read in each tenant's timezone. Demos: `"0 * * * * *"` (every minute) | `0 0 0 * * *` |

Dropped (D-109.2): `JBLINK_SLACK_WEBHOOK_URL`, `JBLINK_CLOUD_DSN`, `JBLINK_SERVER_SSL`,
`JBLINK_SERVER_SSL_DOMAIN`, `JBLINK_SERVER_SSL_EMAIL`, `JBLINK_CERT_STORAGE_PATH`,
`JBLINK_REDIS_SKIP_TLS_VERIFY` and `JBLINK_ENABLE_TELEMETRY` are ignored, with one WARN at start-up
naming any that are set. Use `JBLINK_MONITORING_DSN` for OTLP export and terminate TLS in front of
Jblink.

Migration settings (for `--ledger.command=migrate`, or for start-up with `ledger.migrate-on-startup=true` / `LEDGER_MIGRATE_ON_STARTUP`): `SPRING_FLYWAY_USER` / `SPRING_FLYWAY_PASSWORD`
(`ledger_owner`), plus `LEDGER_DB_APP_PASSWORD` and `LEDGER_DB_ADMIN_PASSWORD`. The V1 baseline
uses those two to set the passwords of the roles it creates.

## Tenants and authentication (07 §1, §4)

- **Platform admin:** `X-Platform-Key: <ledger.security.platform-admin-key>`
  (`LEDGER_SECURITY_PLATFORM_ADMIN_KEY`) manages tenants under `/admin/tenants` (05 §12). It runs
  as `ledger_admin` (`ledger.datasource.admin.*`; the password is `LEDGER_DB_ADMIN_PASSWORD`).
- **Tenant master key:** `X-Jblink-Key: mk_<tenant_id>_<secret>`. Only a bcrypt hash of the secret is
  stored. Every Spring transaction then runs `set_config('app.tenant_id', <tenant>, true)` first,
  and row-level security shows that tenant's rows only (no tenant bound: no rows).
- **Default tenant:** with `JBLINK_SERVER_SECRET_KEY` (`ledger.tenancy.bootstrap.master-key`) set and
  no tenant yet, the first start-up creates tenant `default`; the log names its id, and its key is
  `mk_<tenant_id>_<JBLINK_SERVER_SECRET_KEY>`. A single-tenant deployment (MFS) names it with
  `JBLINK_DEFAULT_TENANT_NAME` and sets its timezone with `JBLINK_DEFAULT_TENANT_TIMEZONE`.
- **Tenant timezone:** every tenant has an IANA `timezone` (default `Asia/Dhaka`), set on
  `POST`/`PATCH /admin/tenants`; daily jobs use it for the tenant's day boundary, while API
  timestamps stay UTC. A non-IANA value is 400 `TENANT_INVALID_TIMEZONE` (D-109.1).
- **CLI:** `java -jar ledger.jar --ledger.command=create-tenant --name=Acme [--master-key-out=key.txt]`
  creates a tenant and exits, writing the master key to the file (mode 600) or to stdout.
- **Hash chain:** with `ledger.transaction.hashchain.enabled=true` workers seal every transaction
  into its tenant's SHA-256 chain. `java -jar ledger.jar --ledger.command=verify-chain
  [--tenant=<id>]` replays each chain from genesis and exits 0, or 2 naming the tenant,
  `chain_seq` and `transaction_id` of the first divergence; `GET /admin/verify-chain` returns the
  same report to the platform admin.
- **End of day and exports (jledger 17):** at each tenant's local midnight (`ledger.snapshots.cron`
  in the tenant's timezone) the worker takes immutable EOD balance snapshots and checks that
  balances sum to zero per currency and the hash chain verifies; the result is in `eod_runs` and
  `ledger_events` (`ledger.eod.completed` / `ledger.eod.integrity_failed`). `POST /admin/exports`
  streams a tenant's transactions and balance snapshots as CSV to MinIO (`JBLINK_EXPORT_*`;
  compose bucket `jblink-exports`, console http://localhost:9001); `GET /admin/exports/{id}` polls
  it. Retention: [docs/retention-policy.md](docs/retention-policy.md).
- **Daily self-reconciliation** (D-112.1): worker instances recompute every balance (a hot balance
  is its row plus its shards) from its transactions at `ledger.self-recon.cron` (default
  `0 30 0 * * *`, 00:30) in each tenant's own timezone, once per tenant across workers. A clean run
  writes `ledger.self_recon.completed` to `GET /events`; drift writes `ledger.self_recon.drift`
  with the balance ids and amounts and raises counter `ledger.self_recon.drift`. For a demo run it
  every minute: `JBLINK_SELF_RECON_CRON="0 * * * * *"`. `POST /admin/self-recon/run` runs it now:
  the master key for its own tenant, the platform key with `?tenant=<id>` (D-112.2; API keys 403).
  Postman folder 25.
- `ledger.security.secure=false` (`JBLINK_SERVER_SECURE`) opens the tenant API only under profile
  `local`, with a warning, and fails start-up under `prod`. `/admin/**` always needs the platform
  admin, except `POST /admin/self-recon/run`, which the tenant admin may call too.
- Auth failures and tenant admin actions go to the `ledger.audit` logger (`audit event=... k=v`),
  never with keys or secrets.
- **Bearer JWT** (07 §4.2): set `spring.security.oauth2.resourceserver.jwt.issuer-uri` (and
  optionally `jwk-set-uri`) plus `...jwt.audiences`; start-up fails if JWT is on without both. The
  tenant comes from claim `ledger.security.jwt.tenant-claim` (`ledger.tenant_id`), scopes from
  `ledger:<resource>:<action>` values of `scope`/`scp`, roles from `roles` (`tenant_admin` = the
  master key, `platform_admin` = `/admin/**`).
- **Rate limits** (07 §6): `ledger.rate-limit.rps` / `burst` (`JBLINK_RATE_LIMIT_RPS` / `_BURST`),
  per tenant and credential in Redis; a tenant's `settings.rate_limit` overrides them. Unset means
  unlimited. Over the limit: 429 `GEN_RATE_LIMITED` with `Retry-After`.

Compose sets laptop-only defaults for the platform key, the default tenant's secret and the
encryption key.

### Gateway authentication (jledger 19, D-119.1)

By default (`JBLINK_AUTH_MODE=credentials`) the ledger checks every request's credential itself.
Master keys and API keys are bcrypt hashes, so each request costs a bcrypt verification (cost 10,
tens of milliseconds of CPU). Under load that alone caps a 3-CPU ledger at a few dozen requests per
second; see [docs/perf-baseline.md](docs/perf-baseline.md).

With **`JBLINK_AUTH_MODE=gateway`** (`ledger.security.auth-mode`), authentication is done by the
gateway in front of the ledger, and the ledger verifies no credential. It trusts these headers
from the gateway, mapped as a JWT's claims are:

| header | meaning |
|---|---|
| `X-Jblink-Tenant` | the tenant the caller acts for (unknown: 401 `AUTH_MISSING_PRINCIPAL`; suspended: 403 `TENANT_SUSPENDED`) |
| `X-Jblink-Subject` | the caller's id, for logs, audit and `JBLINK_GENERATED_BY` (default `gateway`) |
| `X-Jblink-Roles` | `tenant_admin` (the master key's rights) and/or `platform_admin` (`/admin/**`), space or comma separated |
| `X-Jblink-Scopes` | without `tenant_admin`: the caller's scopes (`transactions:write` ...), judged like an API key's |
| `X-Jblink-Gateway-Secret` | must equal `JBLINK_GATEWAY_SHARED_SECRET` (at least 16 characters; required in gateway mode, start-up fails without it except under profile `local`) |

- `X-Jblink-Key` and `X-Platform-Key` are ignored in this mode: the gateway authenticates tenants
  and platform admins.
- The brute-force guard charges only refusals of the gateway secret, so callers behind the gateway
  cannot lock it out.
- **The ledger must be reachable only through the gateway** (network policy), and the shared
  secret refuses a request that bypasses it. mTLS or a signed header between gateway and ledger
  would be stronger; that is a possible follow-up.
- The test console and the Postman suite use credentials mode; the load suite
  ([load-tests/](load-tests/README.md)) uses gateway mode.

## Database roles (02 §3)

| Role | Created by | Used for |
|---|---|---|
| `ledger_owner` | provisioning (`ops/postgres/init`), or V1 if Flyway runs as a superuser | Runs Flyway, owns schema `ledger` and every object in it |
| `ledger_app` | V1 | Runtime role for the API and workers. No `BYPASSRLS` |
| `ledger_admin` | V1 | `BYPASSRLS`, for platform-admin jobs only |

Flyway runs under `--ledger.command=migrate` (the production path: the runtime container then needs
no owner credentials), or at start-up when `ledger.migrate-on-startup=true` (docker compose). Either
way it connects as `spring.flyway.user`, and the runtime role needs no DDL rights. Concurrent
replicas are serialised by Flyway's Postgres advisory lock. Migrations roll forward only. Each ticket adds its own numbered migration in
`ledger-persistence/src/main/resources/db/migration` (`V<ticket>.<n>__<name>.sql`).

## Build

```sh
./gradlew check
```

`check` runs Spotless (google-java-format), javac with `-Xlint:all -Werror`, Error Prone with
NullAway on `@NullMarked` packages, the unit and Testcontainers integration tests (Docker
required), the ArchUnit rules, and the JaCoCo report and coverage gate (85 % line coverage on
`service.domain` and `service.impl`). There is no CI pipeline yet (A-13).

### Load tests (jledger 19)

```sh
load-tests/run-suite.sh
```

It runs the k6 suite against the compose stack, capped at 8 CPUs and 16 GB with k6 included
(`docker-compose.loadtest.yaml`, profile `loadtest`), in gateway auth mode. The runs cover P2P,
cash-in, a fee pool, a salary batch and a mixed profile, and each hot-account scenario runs
unsharded and sharded. After every run, `:ledger-test-support:loadTestInvariants` checks the
ledger invariants on the database. It takes about 45 minutes; see
[load-tests/README.md](load-tests/README.md). The laptop baseline is in
[docs/perf-baseline.md](docs/perf-baseline.md).

Modules and packages follow 10 §2, with base package `com.jblink.ledger.<module>`. The ArchUnit
rules live in `ledger-app/src/test/java/com/jblink/ledger/architecture`.
`ledger-test-support` provides `LedgerContainers` (singleton `postgres:18` and `redis:8`, migrated as
`ledger_owner`) and `LedgerContainersConfiguration`, which a `@SpringBootTest` imports to connect
as `ledger_app`.
