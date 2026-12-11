# Redis Streams for partition queues, not Redisson RReliableQueue

The spec (04 §3.1) assumed Redisson's `RReliableQueue` for queued transactions, but it is available only in Redisson PRO, and open-source Redisson deprecates `RDelayedQueue`. We use one Redis Stream per partition (`ledger:q:txn:{p}`) read through Redisson `RStream`: a single consumer group with exactly one consumer per partition, enforced by the partition lease (D-4). Messages are acknowledged with `XACK`, unacknowledged messages are redelivered with `XAUTOCLAIM`, and retry and dead-letter queues are separate streams. Delayed work (`scheduled_for`, inflight auto-commit and auto-expiry) sits in a ZSET scored by due time and is moved to its stream by a leader-elected mover. Postgres stays the durable record: the sweeper and stuck-transaction recovery re-drive anything that Redis loses.

## Considered Options
- Redisson PRO `RReliableQueue`: rejected because it needs a paid licence.
- A hand-rolled list pattern (`BLMOVE` plus a processing list and a reaper): rejected because Streams already provide pending-entry tracking, consumer groups and claiming.

Redis availability (a replica and Sentinel failover) is decided in ADR 0004.
