# Redis stays available through Sentinel failover

> Superseded in part by ADR 0005 (single tenant): `(tenant_id, reference)` uniqueness is now `reference` alone.

Jblink keeps its partition queues, balance locks, partition leases, scheduler locks, rate limits and the delayed ZSET in one Redis (ADR 0001). No money is lost if that Redis crashes, because Postgres is the permanent record and the outbox, sweeper and recovery jobs send again anything Redis drops. Queued work stalls until Redis is back, though. To shorten that stall we run Redis as a primary with at least one replica, watched by three Sentinels, and keep AOF with `appendfsync everysec`. When the Sentinels agree the primary is down, they promote a replica, and Redisson (`spring.data.redis.sentinel.master` and `.nodes`) follows the new primary without restarting the app. In the local drill (`docker-compose.redis-ha.yaml`), failover took about 6 s and the transaction API tests passed in full afterwards.

What this costs, and why that is acceptable:

- **Writes since the last replication can be lost.** Replication is asynchronous, so writes the old primary had not yet copied are gone, typically less than a second of them. A lost stream entry is sent again from Postgres by the sweeper and recovery. A lost acknowledgement means the message is delivered again; uniqueness on `(tenant_id, reference)` makes the replay a no-op (04 §1 CG-2).
- **A lock or lease can disappear in a failover.** For a moment two workers can hold the same balance lock or partition lease. Every balance write also runs an optimistic `version` check in the same DB transaction (04 §1 CG-1), so this cannot double-spend. At worst a partition's order slips briefly, the same loss ADR 0002 already accepts.
- **Reads go to the primary.** In Sentinel and cluster mode Redisson reads from replicas by default, and replicas lag. `RedisTopologyConfiguration` sets `readMode` and `subscriptionMode` to `MASTER`. Replicas exist for failover, not for read scaling.
- **`min-replicas-to-write` is off by default.** Turning it on narrows the loss window, but a primary with too few healthy replicas then refuses every write. With a single replica, a primary promoted after a failover has no replica of its own and would refuse writes until the old primary came back. Turn it on only with two or more replicas.

## Considered Options

- **Postgres as the queue** (`FOR UPDATE SKIP LOCKED` with an advisory-lock lease): removes Redis but adds polling load to the database, and still needs Redis or a replacement for locks and rate limits. Kept as the fallback if Redis has to go.
- **Kafka or Redpanda:** one consumer per partition is built in and the log is replicated, but it is heavy to operate, its default partitioner is not Jblink's `fnv1a32`, and delayed work would still need its own scheduler.
- **Redis Cluster:** already supported (`JBLINK_REDIS_DNS` with several addresses). It is for capacity, not needed at our size, and Sentinel is simpler to operate.
