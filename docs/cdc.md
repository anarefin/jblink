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

Each line shows the headers, the key (the event ID) and the value (the event's payload), for example:

```
id:"5b7b0a45-…",seq:1,type:"ledger.created",aggregate_type:"ledger",aggregate_id:"ldg_01a2…"	5b7b0a45-…	{"event":"ledger.created","ledger_id":"ldg_01a2…"}
```

Stop it and delete its data (Kafka log, Debezium offsets, database):

```bash
docker compose --profile cdc down -v
```

## The topic (D-113.1)

One topic, `jblink.events`, for the whole ledger. Jblink is single-tenant (ADR 0005), so every event on the topic belongs to the same ledger. Each record is one `ledger_events` row:

| Part | Content |
|---|---|
| Key | The event ID (`event_id`), as plain text. If the topic has more than one partition, records can arrive out of `seq` order; use the `seq` header to put them back in order |
| Value | `payload`, the JSON object `GET /events` returns as `payload` |
| Header `id` | `event_id` (UUID). Use it to dedupe |
| Headers `seq`, `type`, `aggregate_type`, `aggregate_id` | The row's columns. String values are JSON-quoted (`"ldg_…"`), numbers are not |

## Rules for consumers

- **Dedupe on `event_id`.** Delivery is at least once. After Debezium or Kafka is killed, Debezium resumes from its last stored offset and can send some events again. Keep the `event_id`s you have processed (for example a unique key in your database) and skip repeats.
- `seq` is one sequence for the whole ledger and increases with no gaps. A consumer can also use it to detect a missed record and fall back to `GET /events?after=<seq>`.

## How it is wired

- PostgreSQL runs with `wal_level=logical` in every compose run (D-113.2). Without a replication slot this only makes the WAL slightly bigger, so the default stack behaves and starts as before.
- `ops/postgres/init/02-jblink-cdc.sh` creates the role `jblink_cdc` (`LOGIN REPLICATION`, password `JBLINK_CDC_PASSWORD`, default `jblink_cdc_dev`) when the database is first initialised. Only a superuser can grant `REPLICATION`, so a migration cannot do it.
- Migration `V113.1__cdc_publication.sql` grants `jblink_cdc` `SELECT` on `ledger.ledger_events` and creates the publication `jblink_cdc_events` for that table only, inserts only, with `publish_via_partition_root = true`. `ledger_events` is partitioned by month; through the root, rows of every partition (including future ones) arrive as `ledger.ledger_events`. Where the role does not exist yet the migration creates it without login; enable it as a superuser with `ALTER ROLE jblink_cdc LOGIN REPLICATION PASSWORD '…'`. The role needs no special rights beyond that `SELECT` grant: it reads every row of `ledger_events`, which all belong to the one ledger.
- Debezium uses the replication slot `jblink_cdc_events`. On its first start it snapshots the events already written, then streams. Its offsets live in the `debezium-data` volume.
- Debezium stops when Kafka does not acknowledge a record within 30 seconds (`debezium.sink.kafka.wait.message.delivery.timeout.ms`), for example while Kafka is down. **Whatever runs Debezium must restart it**; compose does (`restart: unless-stopped`). The slot keeps the WAL until Debezium has confirmed it, so after the restart it sends again what is missing.
- The producer sends one request at a time (`max.in.flight.requests.per.connection=1`). Do not raise it. With Kafka's default of 5, the first batch for a new partition can be refused because the partition's leader is not ready, while the second batch is accepted. Kafka then refuses every retry of the first batch (`OUT_OF_ORDER_SEQUENCE_NUMBER`), and those events stay off the topic until Debezium gives up and is restarted.

**Watch the slot.** A slot whose consumer is gone keeps WAL forever and can fill the disk. If you stop using CDC on a database, drop the slot: `SELECT pg_drop_replication_slot('jblink_cdc_events');`.

## Tests

`CdcOutboxIT` and `CdcChaosIT` (module `ledger-app`, tag `cdc`) start PostgreSQL, Kafka and Debezium Server with Testcontainers, using the same init scripts and Debezium configuration as compose. When an event does not arrive they leave Debezium's log, a dump of the topic and the event rows in `ledger-app/build/cdc-diagnostics/`. The first checks that every event (snapshot and streamed) reaches the topic and that a deduping consumer processes each once. The second (the Phase 3 gate) kills Kafka and then Debezium while transactions are posted, checks that `GET /events` stays gap-free, and that afterwards every event is on Kafka. They run in the CI profile, not in `check`:

```bash
./gradlew :ledger-app:invariantTest --tests 'com.jblink.ledger.cdc.*'
```
