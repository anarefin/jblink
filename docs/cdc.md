# Events on Kafka: the `cdc` profile

The event log (`ledger.ledger_events`, see [events.md](events.md)) can also be streamed to Kafka. Debezium reads the PostgreSQL write-ahead log and sends every new event row to one Kafka topic through its Outbox Event Router. The app writes nothing extra and does not know Kafka exists (jledger ticket 13, decisions D-113.1 and D-113.2).

`GET /events` stays the source of truth. If Kafka or Debezium is down the ledger keeps working and the feed stays complete; when they come back Debezium sends what it missed.

## Run it

```bash
docker compose --profile cdc up -d --build   # the default stack plus kafka and debezium
```

This adds two services to the default stack:

| Service | What it is | Address |
|---|---|---|
| `kafka` | Apache Kafka 4.4, one node in KRaft mode (no ZooKeeper) | `kafka:9092` from containers, `localhost:29092` from the laptop |
| `debezium` | Debezium Server 3.7 with the PostgreSQL connector and the Kafka sink, configured in `ops/debezium/application.properties` | none (it only talks to PostgreSQL and Kafka) |

Post something (a ledger, a balance, a transaction) and read the topic:

```bash
docker compose exec kafka /opt/kafka/bin/kafka-console-consumer.sh \
  --bootstrap-server localhost:9092 --topic jblink.events --from-beginning \
  --property print.key=true --property print.headers=true
```

Each line shows the headers, the key (the tenant ID) and the value (the event's payload), for example:

```
id:"5b7b0a45-…",tenant_id:"tnt_01a2…",seq:1,type:"ledger.created",aggregate_type:"ledger",aggregate_id:"ldg_01a2…"	tnt_01a2…	{"event":"ledger.created","ledger_id":"ldg_01a2…"}
```

Stop it and delete its data (Kafka log, Debezium offsets, database):

```bash
docker compose --profile cdc down -v
```

## The topic (D-113.1)

One topic, `jblink.events`, for all tenants. Each record is one `ledger_events` row:

| Part | Content |
|---|---|
| Key | `tenant_id`, as plain text. One tenant's events go to one partition, so they arrive in `seq` order |
| Value | `payload`, the JSON object `GET /events` returns as `payload` |
| Header `id` | `event_id` (UUID). Use it to dedupe |
| Headers `tenant_id`, `seq`, `type`, `aggregate_type`, `aggregate_id` | The row's columns. String values are JSON-quoted (`"tnt_…"`), numbers are not |

Why one topic keyed by tenant and not a topic per tenant: tenants are created at runtime, and a topic per tenant would need topic creation and ACLs for each. One keyed topic keeps per-tenant order and needs nothing per tenant.

## Rules for consumers

- **Filter on `tenant_id`.** Debezium connects as the role `jblink_cdc`, which bypasses row-level security (it must, to read every tenant's rows). The topic therefore holds every tenant's events. A consumer that serves one tenant must drop records whose key is another tenant's ID. Don't give a tenant direct access to this topic.
- **Dedupe on `event_id`.** Delivery is at least once. After Debezium or Kafka is killed, Debezium resumes from its last stored offset and can send some events again. Keep the `event_id`s you have processed (for example a unique key in your database) and skip repeats.
- Within a tenant, `seq` increases with no gaps. A consumer can also use it to detect a missed record and fall back to `GET /events?after=<seq>`.

## How it is wired

- PostgreSQL runs with `wal_level=logical` in every compose run (D-113.2). Without a replication slot this only makes the WAL slightly bigger, so the default stack behaves and starts as before.
- `ops/postgres/init/02-jblink-cdc.sh` creates the role `jblink_cdc` (`LOGIN REPLICATION BYPASSRLS`, password `JBLINK_CDC_PASSWORD`, default `jblink_cdc_dev`) when the database is first initialised. Only a superuser can grant `REPLICATION`, so a migration cannot do it.
- Migration `V113.1__cdc_publication.sql` grants `jblink_cdc` `SELECT` on `ledger.ledger_events` and creates the publication `jblink_cdc_events` for that table only, inserts only, with `publish_via_partition_root = true`. `ledger_events` is partitioned by month; through the root, rows of every partition (including future ones) arrive as `ledger.ledger_events`. Where the role does not exist yet the migration creates it without login; enable it as a superuser with `ALTER ROLE jblink_cdc LOGIN REPLICATION BYPASSRLS PASSWORD '…'`.
- Debezium uses the replication slot `jblink_cdc_events`. On its first start it snapshots the events already written, then streams. Its offsets live in the `debezium-data` volume.
- While Kafka is down Debezium waits (its producer never times out). If it dies, compose restarts it (`restart: unless-stopped`). Either way the slot keeps the WAL until Debezium has confirmed it.

**Watch the slot.** A slot whose consumer is gone keeps WAL forever and can fill the disk. If you stop using CDC on a database, drop the slot: `SELECT pg_drop_replication_slot('jblink_cdc_events');`.

## Tests

`CdcOutboxIT` and `CdcChaosIT` (module `ledger-app`, tag `cdc`) start PostgreSQL, Kafka and Debezium Server with Testcontainers, using the same init scripts and Debezium configuration as compose. The first checks that every event (snapshot and streamed) reaches the topic and that a deduping consumer processes each once. The second (the Phase 3 gate) kills Kafka and then Debezium while transactions are posted, checks that `GET /events` stays gap-free, and that afterwards every event is on Kafka. They run in the CI profile, not in `check`:

```bash
./gradlew :ledger-app:invariantTest --tests 'com.jblink.ledger.cdc.*'
```
