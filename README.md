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

## Quick start (for someone new to all of this)

Jblink is a **ledger**: a database of money movements that never loses or invents money. Other
services (for example the company's API gateway) call it over HTTPS to create balances and move
money between them. It serves one business (it is *single-tenant*), and it does not use passwords or
API keys. Instead every caller proves who it is with a **certificate**. This section gets it running
on your laptop in four steps and explains each one.

You need: Docker with Compose v2 (`docker compose version` prints v2.x), `curl` and `openssl`.
No Java is needed: the Docker image builds the app. Everything runs with docker compose; there is
no Kubernetes on a laptop.

### Words you will meet

- **TLS / HTTPS**: the encryption your browser uses. Normally only the *server* shows a certificate.
- **mTLS (mutual TLS)**: *both* sides show a certificate. The ledger only accepts a request from a
  caller whose certificate was signed by a certificate authority (CA) it trusts.
- **Certificate and key**: a certificate (`<name>.pem`) is a signed ID card; the private key
  (`<name>-key.pem`) proves you own it. Never share or commit a `-key.pem` file.
- **SPIFFE ID**: the caller's name written inside its certificate, e.g. `spiffe://jblink.local/gateway`.
- **Envoy**: a proxy. In docker compose an Envoy container listens on port **8443**, checks your
  certificate, and passes the request to the ledger with an `X-Forwarded-Client-Cert` (**XFCC**)
  header that says which certificate it checked. In production Istio's Envoy sidecar does the same job.
- **Role**: what a caller may do. The ledger maps each SPIFFE ID to roles (see the table below).

More words in [`GLOSSARY.md`](GLOSSARY.md); the reasons for this design are in
[ADR 0005](docs/adr/0005-single-tenant-mtls-caller-identity.md).

### Step 1: make the development certificates

```sh
scripts/dev-certs.sh
```

This creates a private development CA and one certificate per caller in `dev-certs/` (git-ignored).
You run it once; run it again if the certificates expire or you delete the folder. These
certificates are for your laptop only. Each caller gets `<name>.pem` (the certificate) and
`<name>-key.pem` (the private key); `ca.pem` is the CA.

| Certificate | SPIFFE ID | Roles | Use it for |
|---|---|---|---|
| `gateway` | `spiffe://jblink.local/gateway` | `poster`, `reader` | everyday calls: create balances and transactions, read everything |
| `admin` | `spiffe://jblink.local/admin` | `admin` | create ledgers and balance monitors; `/admin/**`: verify-chain, exports, self-recon |
| `recon` | `spiffe://jblink.local/recon` | `ops_recon` | reconciliation and matching rules |
| `console` | `spiffe://jblink.local/console` | all roles | the test console UI (below) |
| `k6` | `spiffe://jblink.local/k6` | `poster`, `reader`, `admin` | the load tests |

What the roles allow: `poster` creates, commits and voids transactions (inflight and bulk
included); `reader` calls every GET and read query; `ops_recon` runs reconciliation and edits
matching rules; `admin` can do everything.

### Step 2: start the stack

```sh
docker compose up --build            # postgres:18.7, redis:8.12, MinIO, the ledger and Envoy
```

The first build takes a few minutes. Leave it running and open a second terminal.

> Upgrading from an older checkout? The database layout was rewritten (ADR 0005), so delete the
> old data first: `docker compose down -v`. Otherwise start-up fails with a Flyway checksum mismatch.

### Step 3: call it

```sh
curl --cert dev-certs/gateway.pem --key dev-certs/gateway-key.pem --cacert dev-certs/ca.pem \
  https://localhost:8443/health          # {"status":"UP"}

curl --cert dev-certs/admin.pem --key dev-certs/admin-key.pem --cacert dev-certs/ca.pem \
  -H 'Content-Type: application/json' -d '{"name":"wallets"}' \
  https://localhost:8443/ledgers         # creates a ledger and returns its ledger_id
```

What each part means: `--cert` and `--key` are *your* certificate and key (who you are);
`--cacert` is the CA that signed the *server's* certificate, so curl can trust it. The second call uses `admin`
because only that role may create ledgers; `gateway` creates balances and transactions, `recon` calls
reconciliation.

### Step 4: understand the errors

| You see | It means | Fix |
|---|---|---|
| curl fails during the TLS handshake (`alert certificate required`, `unknown ca`) | Envoy refused your certificate before the ledger saw the request | pass `--cert`/`--key`; re-run `scripts/dev-certs.sh` |
| 401 `AUTH_MISSING_PRINCIPAL` | the ledger got no trusted XFCC header: you called the app directly instead of through Envoy on 8443 | call `https://localhost:8443` |
| 403 | your certificate is valid, but its SPIFFE ID is not in `ledger.security.callers` or lacks the role | use a certificate with the right role (table above) |

### Next steps

A step-by-step guide with a seeding Postman collection for every endpoint:
[`docs/run-and-test-guide.html`](docs/run-and-test-guide.html) (collection in
[`docs/postman/`](docs/postman/); Postman sends the client certificate from Settings >
Certificates). The API reference is [`docs/documentation/index.html`](docs/documentation/index.html).

API tests (Newman, happy path plus negative cases for every endpoint), see [`api-tests/`](api-tests/README.md):

```sh
./gradlew apiTestStack apiTest           # start docker compose, run every folder
./gradlew apiTest -PapiFolder=07         # one API folder (+ the folders it depends on)
```

Reports: `build/reports/newman/` (HTML and JUnit).

What starts (`docker-compose.yaml`):

| Service | Purpose |
|---|---|
| `envoy` | The front door. Terminates mTLS on :8443 with the `dev-certs/` CA and forwards to the ledger with the XFCC header |
| `postgres` | PostgreSQL 18.7. On first start, `ops/postgres/init/01-ledger-owner.sh` creates the `ledger_owner` role |
| `redis` | Redis 8.12 with AOF (`appendfsync everysec`) for queue durability |
| `minio` | S3-compatible object store for the EOD CSV exports. Console on :9001 |
| `frontend` | Test console UI on :3001, only under the `ui` profile (see below) |
| `kafka`, `debezium` | Kafka (KRaft) on localhost:29092 and Debezium Server, only under the `cdc` profile (see below) |
| `ledger` | The API and the workers (`SPRING_PROFILES_ACTIVE=api,worker`) on port 5001 inside the compose network. It trusts XFCC only from Envoy's address (`JBLINK_TRUSTED_PROXY_CIDRS`), so always go through :8443. With `LEDGER_MIGRATE_ON_STARTUP=true` it applies the Flyway migrations as `ledger_owner` at start-up, then serves as `ledger_app` |

### Test console UI (frontend/)

A Next.js 16 web console for exploring and testing every endpoint without prior ledger knowledge:
guided "Getting started" checklist, step-by-step tutorials, one page per feature with friendly forms,
a one-click **Seed demo data**, and every happy/unhappy scenario from the Postman collection
runnable in the browser with pass/fail and plain-English error explanations.

```sh
docker compose --profile ui up -d --build   # backend + console → http://localhost:3001
docker compose up -d                        # backend only (unchanged)
```

Local development against a running backend (Node 20.9+):

```sh
cd frontend
cp .env.example .env.local   # docker-compose defaults; points at dev-certs/console.*
npm install
npm run dev -- -p 3001       # http://localhost:3001
npm run gen                  # regenerate scenarios from docs/postman + endpoints from openapi/
npm run gen:openapi          # refresh the OpenAPI snapshot from a running backend
npm run e2e                  # Playwright smoke test: seed + run every scenario (stack must be up)
```

The browser never talks to the backend directly (CORS is off there): it calls the console's
`/api/jblink/**` proxy, which runs on the server side and calls Envoy on :8443 with the `console`
client certificate (`spiffe://jblink.local/console`, all roles). The certificate paths and the
ledger URL come from server-side environment variables; see `frontend/.env.example`. Your browser
never holds the key. Port 3000 is left to Grafana.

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
   The readiness check (see Observability) stays `UP`; the app follows on its own.
4. Run the transactions again; they pass.
5. `docker compose -f docker-compose.yaml -f docker-compose.redis-ha.yaml start redis`. The old
   primary comes back as a replica of the new one (`redis-cli info replication` shows `role:slave`).

In other environments, set `SPRING_DATA_REDIS_SENTINEL_MASTER` (the name the Sentinels monitor) and
`SPRING_DATA_REDIS_SENTINEL_NODES` (comma-separated `host:port` of the Sentinels). Those win over
`SPRING_DATA_REDIS_URL`. Run two or more replicas before turning on `min-replicas-to-write`; ADR
0004 explains why.

### Observability (09 §2, §5)

```sh
C="--cert dev-certs/gateway.pem --key dev-certs/gateway-key.pem --cacert dev-certs/ca.pem"
curl $C -H "Authorization: Bearer ledger_metrics_dev_token" https://localhost:8443/metrics  # Prometheus scrape
curl $C https://localhost:8443/actuator/health/readiness   # db, redis, outboxLag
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
- Metric names start with `ledger.`; build them with `LedgerMetrics` (`service.metrics`).
- Spans (HTTP, JDBC) are always created with W3C propagation. `JBLINK_ENABLE_OBSERVABILITY`
  (`management.tracing.export.otlp.enabled`) exports them over OTLP/HTTP to `JBLINK_MONITORING_DSN`
  (a base URL; `/v1/traces` is appended).
- Outside profile `local`, logs are ECS JSON with the MDC keys `request_id`,
  `principal` (the caller's SPIFFE ID), `trace_id` and `span_id`. Never log credentials or PII. Jblink stores no people (D-105.1): products own PII and keep it out of `meta_data`.

### Events on Kafka (jledger 13, D-113.1)

```sh
docker compose --profile cdc up -d --build   # adds Kafka (KRaft) and Debezium Server
docker compose exec kafka /opt/kafka/bin/kafka-console-consumer.sh --bootstrap-server localhost:9092 \
  --topic jblink.events --from-beginning --property print.key=true --property print.headers=true
docker compose --profile cdc down -v         # stop it and delete its data
```

Debezium's Outbox Event Router sends every `ledger_events` row to topic `jblink.events`: value
the event payload, header `id` the `event_id`. Delivery is at least once, so consumers must dedupe
on `event_id`. See [docs/cdc.md](docs/cdc.md) for the message key and the full contract.

The credentials in the compose file are **laptop-only defaults**: never use them anywhere else.
The Postgres, Redis and MinIO ports are bound to loopback (`127.0.0.1`) only. Callers go
through Envoy on :8443. Override the defaults through environment
variables or a git-ignored `.env` file: `POSTGRES_PASSWORD`, `LEDGER_OWNER_PASSWORD`, `LEDGER_DB_APP_PASSWORD`,
`MINIO_ROOT_USER`, `MINIO_ROOT_PASSWORD`, `JBLINK_CDC_PASSWORD`.
`docker compose down -v` deletes the volumes. Do this after changing `LEDGER_OWNER_PASSWORD`,
because the init script only runs on an empty data directory, and if start-up fails with a Flyway
checksum mismatch on a database migrated by an older build.

## Configuration

Settings bind to validated records under the `ledger` prefix (09 §1). The defaults are in
`src/main/resources/application.yml`: `server.port` is 5001 and virtual threads are on.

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

Pool, queue, timezone and caller variables (jledger 09, ADR 0005). Durations are Go style (`90s`, `5m`, `1h30m`;
a bare number is seconds); a malformed value fails start-up naming the variable:

| Variable | Spring property | Default |
|---|---|---|
| `JBLINK_TIMEZONE` | business timezone for end of day, daily jobs, self-recon and statements (IANA zone ID; invalid fails start-up). API timestamps stay UTC | `UTC` |
| `JBLINK_TRUSTED_PROXY_CIDRS` | `ledger.security.trusted-proxy-cidrs`: addresses of the mTLS proxy whose XFCC header the ledger believes | compose: Envoy's network |
| `JBLINK_DATABASE_MAX_OPEN_CONNS` | `spring.datasource.hikari.maximum-pool-size` | 50 |
| `JBLINK_DATABASE_MAX_IDLE_CONNS` | `spring.datasource.hikari.minimum-idle` | 25 |
| `JBLINK_DATABASE_CONN_MAX_LIFETIME` | `spring.datasource.hikari.max-lifetime` | 30m |
| `JBLINK_DATABASE_CONN_MAX_IDLE_TIME` | `spring.datasource.hikari.idle-timeout` | 5m |
| `JBLINK_DATABASE_CONNECTION_TIMEOUT` | `spring.datasource.hikari.connection-timeout` | 30s |
| `JBLINK_REDIS_POOL_SIZE` | `ledger.redis.pool.size` (Redisson; the primary's pool under Sentinel/cluster) | Redisson's (64) |
| `JBLINK_REDIS_MIN_IDLE_CONNS` | `ledger.redis.pool.min-idle` | Redisson's (24) |
| `JBLINK_REDIS_CONN_MAX_IDLE_TIME` | `ledger.redis.pool.idle-timeout` (keep below any proxy idle timeout) | Redisson's (10s) |
| `JBLINK_QUEUE_NUMBER_OF_QUEUES` | `ledger.queue.number-of-queues` (drain the queues before changing it) | 20 |
| `JBLINK_QUEUE_MAX_CONCURRENT_SAVES` | `ledger.queue.max-concurrent-saves` (queued saves running at once per process) | 20 |
| `JBLINK_QUEUE_SAVE_WAIT_TIMEOUT` | `ledger.queue.save-wait-timeout` (wait for a save slot, then 503 `QUEUE_BACKPRESSURE`) | 2s |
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
| `JBLINK_SELF_RECON_CRON` | `ledger.self-recon.cron`: daily self-reconciliation, six-field Spring cron read in `JBLINK_TIMEZONE`. Demos: `"0 * * * * *"` (every minute) | `0 30 0 * * *` |
| `JBLINK_SELF_RECON_ENABLED` | `ledger.self-recon.enabled` (worker instances only; `POST /admin/self-recon/run` works either way) | true |
| `JBLINK_SELF_RECON_TICK` | `ledger.self-recon.tick`: how often a worker checks whether the cron fired | 15s |
| `JBLINK_SNAPSHOTS_CRON` | `ledger.snapshots.cron`: end of day (EOD snapshots and integrity check, D-117.1), six-field Spring cron read in `JBLINK_TIMEZONE`. Demos: `"0 * * * * *"` (every minute) | `0 0 0 * * *` |

Dropped (D-109.2): `JBLINK_SLACK_WEBHOOK_URL`, `JBLINK_CLOUD_DSN`, `JBLINK_SERVER_SSL`,
`JBLINK_SERVER_SSL_DOMAIN`, `JBLINK_SERVER_SSL_EMAIL`, `JBLINK_CERT_STORAGE_PATH`,
`JBLINK_REDIS_SKIP_TLS_VERIFY` and `JBLINK_ENABLE_TELEMETRY` are ignored, with one WARN at start-up
naming any that are set. Use `JBLINK_MONITORING_DSN` for OTLP export. TLS is terminated in front of Jblink by the mTLS
proxy (ADR 0005).

Migration settings (for `--ledger.command=migrate`, or for start-up with `ledger.migrate-on-startup=true` / `LEDGER_MIGRATE_ON_STARTUP`): `SPRING_FLYWAY_USER` / `SPRING_FLYWAY_PASSWORD`
(`ledger_owner`), plus `LEDGER_DB_APP_PASSWORD`. The V1 baseline uses it to set the password of
the `ledger_app` role it creates.

## Caller identity and operations (07, ADR 0005)

- **Who may call:** `ledger.security.callers` lists each allowed SPIFFE ID with its roles
  (`{spiffe-id, roles}`); compose ships the five dev identities from the quick start. A caller not
  in the list gets 403, as does a caller whose roles do not cover the endpoint.
- **How the ledger learns the caller:** the mTLS proxy (Envoy in compose, Istio's sidecar in the
  production reference, manifests in `deploy/istio/`) verifies the client certificate and sets
  `X-Forwarded-Client-Cert`, replacing any value the client sent. The ledger reads the closest-hop
  `URI=spiffe://...` from it, and only when the request comes from `ledger.security.trusted-proxy-cidrs`
  (`JBLINK_TRUSTED_PROXY_CIDRS`). No header or an untrusted sender: 401 `AUTH_MISSING_PRINCIPAL`.
- **Audit:** the SPIFFE ID is recorded as the actor in the audit trail (`ledger.audit` logger,
  `audit event=... k=v`) and on journal entries. Certificates and keys are never logged.
- **Hash chain:** with `ledger.transaction.hashchain.enabled=true` workers seal every transaction
  into one SHA-256 chain. `java -jar ledger.jar --ledger.command=verify-chain` replays it from
  genesis and exits 0, or 2 naming the `chain_seq` and `transaction_id` of the first divergence;
  `GET /admin/verify-chain` (role `admin`) returns the same report.
- **End of day and exports (jledger 17):** at local midnight in `JBLINK_TIMEZONE`
  (`ledger.snapshots.cron`) the worker takes immutable EOD balance snapshots and checks that
  balances sum to zero per currency and the hash chain verifies; the result is in `eod_runs` and
  `ledger_events` (`ledger.eod.completed` / `ledger.eod.integrity_failed`). `POST /admin/exports`
  (role `admin`) streams transactions and balance snapshots as CSV to MinIO (`JBLINK_EXPORT_*`;
  compose bucket `jblink-exports`, console http://localhost:9001); `GET /admin/exports/{id}` polls
  it. Retention: [docs/retention-policy.md](docs/retention-policy.md).
- **Daily self-reconciliation** (D-112.1): worker instances recompute every balance (a hot balance
  is its row plus its shards) from its transactions at `ledger.self-recon.cron` (default
  `0 30 0 * * *`, 00:30 in `JBLINK_TIMEZONE`), once across workers. A clean run writes
  `ledger.self_recon.completed` to `GET /events`; drift writes `ledger.self_recon.drift` with the
  balance ids and amounts and raises counter `ledger.self_recon.drift`. For a demo run it every
  minute: `JBLINK_SELF_RECON_CRON="0 * * * * *"`. `POST /admin/self-recon/run` (role `admin`) runs
  it now. Postman folder 25.
- **Rate limits** (07): `ledger.rate-limit.rps` / `burst` (`JBLINK_RATE_LIMIT_RPS` / `_BURST`),
  per caller in Redis. Unset means unlimited. Over the limit: 429 `GEN_RATE_LIMITED` with
  `Retry-After`.

## Database roles (02 §3)

| Role | Created by | Used for |
|---|---|---|
| `ledger_owner` | provisioning (`ops/postgres/init`), or V1 if Flyway runs as a superuser | Runs Flyway, owns schema `ledger` and every object in it |
| `ledger_app` | V1 | Runtime role for the API and workers |
| `jblink_cdc` | `ops/postgres/init/02-jblink-cdc.sh` (`cdc` profile) | Debezium's replication role, reads `ledger_events` only |

Flyway runs under `--ledger.command=migrate` (the production path: the runtime container then needs
no owner credentials), or at start-up when `ledger.migrate-on-startup=true` (docker compose). Either
way it connects as `spring.flyway.user`, and the runtime role needs no DDL rights. Concurrent
replicas are serialised by Flyway's Postgres advisory lock. Migrations roll forward only. Each ticket adds its own numbered migration in
`src/main/resources/db/migration` (`V<ticket>.<n>__<name>.sql`).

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
(`docker-compose.loadtest.yaml`, profile `loadtest`), calling through Envoy with the `k6`
certificate. The runs cover P2P,
cash-in, a fee pool, a salary batch and a mixed profile, and each hot-account scenario runs
unsharded and sharded. After every run, `loadTestInvariants` checks the
ledger invariants on the database. It takes about 45 minutes; see
[load-tests/README.md](load-tests/README.md). The laptop baseline is in
[docs/perf-baseline.md](docs/perf-baseline.md); it was recorded when Jblink was multi-tenant
and needs re-measuring after ADR 0005.

### Project layout

Jblink is one Spring Boot project (ADR 0009): `src/main` holds the application and `src/test` the
tests. The packages are layered (10 §2), with base package `com.jblink.ledger`:

```
common -> persistence -> service -> queue / security -> integration -> web -> app
```

A layer may use only the layers to its left. `queue` and `security` sit side by side, and neither
uses the other. The ArchUnit rules in `src/test/java/com/jblink/ledger/architecture` enforce this
order and the 10 §3 rules (no cycles between top-level packages, only services are
`@Transactional`, no `double` in money paths, and so on).

Test support lives in `src/test/java/com/jblink/ledger/testsupport`. `LedgerContainers` holds the
singleton `postgres:18` and `redis:8`, migrated as `ledger_owner`. A `@SpringBootTest` imports
`LedgerContainersConfiguration` to connect as `ledger_app`, or `IsolatedDatabase` to get a
migrated database of its own. The persistence, service and queue tests boot slice apps
(`PersistenceTestApplication`, `ServiceTestApplication`, `QueueTestApplication`) marked
`@SliceTestApplication`. Those slices load only their own layers and do not read `application.yml`.
